package com.codeatlas.core;

import com.codeatlas.parser.api.ParseRequest;
import com.codeatlas.parser.api.ParseResult;
import com.codeatlas.parser.api.RepositoryParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A file that a parser cannot handle must fail on its own and leave the rest of the scan complete. */
class BadFileTest {

    static final String GOOD_ADA = "package Good is\n   procedure Run;\nend Good;\n";

    @TempDir
    Path repo;

    private void write(String path, String content) throws IOException {
        Path file = repo.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static String list(String item, String separator, int count) {
        return String.join(separator, Collections.nCopies(count, item));
    }

    private void writeGoodFiles() throws IOException {
        write("good/Good.java", "package good; class Good { int twice(int a) { return a > 1 ? a * 2 : 0; } }\n");
        write("good/good.ads", GOOD_ADA);
        write("good/good.properties", "handler=com.example.Handler\n");
        write("good/good.sql", "CREATE TABLE good (id INT);\n");
        write("good/pom.xml", "<project><artifactId>good</artifactId></project>\n");
    }

    /** The scan must finish, analyze the five good files, and name exactly the files in "bad". */
    private void assertOnlyBadFilesFail(String heap) throws Exception {
        TreeSet<String> bad = new TreeSet<>();
        try (var files = Files.list(repo.resolve("bad"))) {
            files.forEach(f -> bad.add("bad/" + f.getFileName()));
        }
        String output = ScanInSmallJvm.scan(repo, heap);
        assertTrue(output.contains("analyzed=5 partial=true"), output);
        assertEquals(List.copyOf(bad), output.lines().filter(l -> l.startsWith("failed: "))
                .map(l -> l.substring("failed: ".length())).toList(), output);
    }

    @Test
    @Timeout(120)
    void deeplyNestedCodeFailsAlone() throws Exception {
        writeGoodFiles();
        write("bad/Nested.java", "class A { int x = " + "(".repeat(100_000) + "1" + ")".repeat(100_000) + "; }\n");
        write("bad/Sum.java", "class A { int x = " + list("1", "+", 100_000) + "; }\n");
        write("bad/Text.java", "class A { String x = " + list("\"a\"", "+", 100_000) + "; }\n");
        write("bad/dots.adb", "procedure A is\nbegin\n   " + list("a", ".", 200_000) + ";\nend A;\n");
        write("bad/call.adb", "procedure A is\nbegin\n   " + list("a", ".", 200_000) + "(1);\nend A;\n");
        write("bad/with.adb", "with " + list("a", ",", 200_000) + ";\nprocedure A is\nbegin\n null;\nend A;\n");
        write("bad/variables.ads", "package A is\n   " + list("a", ",", 200_000) + " : Integer;\nend A;\n");
        write("bad/dots.properties", "x=" + list("a", ".", 200_000) + ".Name\n");
        assertOnlyBadFilesFail("-Xmx256m");
    }

    @Test
    @Timeout(120)
    void longNamesAndRepeatedTextFailAlone() throws Exception {
        writeGoodFiles();
        String name = "n".repeat(1_000_000);
        StringBuilder methods = new StringBuilder();
        for (int i = 0; i < 3_000; i++) {
            methods.append("void m").append(i).append("() { } ");
        }
        write("bad/Type.java", "package a; class " + name + " { " + methods + "}\n");
        write("bad/Package.java", "package " + name + "; class A { " + methods + "}\n");
        write("bad/long.ads", "package " + name + " is\n" + "   procedure P;\n".repeat(3_000) + "end A;\n");
        write("bad/long.sql", "CREATE TABLE " + name + " (" + list("c INT", ", ", 3_000) + ");\n");
        write("bad/long.gpr", "project " + name + " is\nend A;\n");
        // Every nested type repeats the names of all its owners, although each name is short.
        String part = "N".repeat(900);
        StringBuilder nested = new StringBuilder();
        for (int i = 0; i < 300; i++) {
            nested.append("class ").append(part).append(i).append(" { ").append("int a; int b; ".repeat(20));
        }
        write("bad/Repeated.java", nested + "}".repeat(300) + "\n");
        assertOnlyBadFilesFail("-Xmx256m");
    }

    /** A parser that has a defect of its own. */
    private static final class ThrowingParser implements RepositoryParser {
        private final Runnable defect;

        ThrowingParser(Runnable defect) {
            this.defect = defect;
        }

        @Override
        public String languageId() {
            return "text";
        }

        @Override
        public String displayName() {
            return "text";
        }

        @Override
        public boolean supports(ParseRequest request) {
            return request.extension().equals("txt");
        }

        @Override
        public ParseResult parse(ParseRequest request) {
            if (request.relativePath().equals("bad.txt")) {
                defect.run();
            }
            return ParseResult.empty("text", request.relativePath());
        }
    }

    private static void recurse() {
        recurse();
    }

    @Test
    @Timeout(60)
    void anErrorInAParserFailsOnlyThatFile() throws IOException {
        write("bad.txt", "a");
        write("good.txt", "a");
        for (Runnable defect : List.<Runnable>of(BadFileTest::recurse,
                () -> { throw new IllegalStateException("defect"); },
                () -> { throw new NoClassDefFoundError("defect"); })) {
            PipelineResult result = new CodeAtlasPipeline(ParserRegistry.of(new ThrowingParser(defect)))
                    .run(repo, PipelineConfig.defaults());
            assertEquals(1, result.coverage().filesAnalyzed());
            assertEquals(1, result.coverage().filesFailed());
            assertTrue(result.coverage().isPartial());
            assertEquals("bad.txt", result.failures().get(0).path());
            assertTrue(!result.failures().get(0).reason().isBlank());
        }
    }
}
