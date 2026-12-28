package com.codeatlas.parser.treesitter;

import com.codeatlas.core.CodeAtlasPipeline;
import com.codeatlas.core.PipelineConfig;
import com.codeatlas.core.PipelineResult;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.parser.api.ParseRequest;
import com.codeatlas.parser.api.ParseResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Files that are built to use much time or memory. Each must finish, alone, as a failed or complete file. */
class PythonLimitsTest {

    @TempDir
    Path repo;

    private static ParseResult parse(String content) {
        return new PythonParser().parse(new ParseRequest("a.py", Path.of("a.py"), content, "h", "python"));
    }

    private static long references(ParseResult r) {
        return r.relationships().stream().filter(x -> x.kind() == RelationshipKind.REFERENCES).count();
    }

    /** Scans in a JVM with little memory and returns what the main method below printed. */
    private String scanWithHeap(String heap) throws IOException, InterruptedException {
        Path log = Files.createTempFile("scan", ".log");
        try {
            Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    heap, "-Duser.home=" + System.getProperty("user.home"),
                    "-cp", System.getProperty("java.class.path"),
                    PythonLimitsTest.class.getName(), repo.toString())
                    .redirectErrorStream(true).redirectOutput(log.toFile()).start();
            try {
                assertTrue(process.waitFor(90, TimeUnit.SECONDS), "the scan did not finish in time");
            } finally {
                process.destroyForcibly().waitFor();
            }
            return Files.readString(log, StandardCharsets.UTF_8);
        } finally {
            Files.delete(log);
        }
    }

    public static void main(String[] args) {
        PipelineResult result = CodeAtlasPipeline.withDiscoveredParsers().run(Path.of(args[0]),
                PipelineConfig.defaults());
        System.out.println("analyzed=" + result.coverage().filesAnalyzed()
                + " partial=" + result.coverage().isPartial() + " " + result.failures());
    }

    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aLongAttributeChainOfAnImportFails() {
        ParseResult r = parse("import a\nx = a" + "._b".repeat(8_000) + "\n");
        assertEquals("Line 2 has a name or reference that is longer than 1000 bytes",
                r.issues().get(0).message());
        assertEquals(1, r.entities().size());
    }

    /** No limit applies here, so these files show that the work itself is linear. */
    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void deepOrRepeatedPrivateNamesTakeLinearTime() {
        int n = 8_000;
        for (String source : List.of(
                "def _b(): pass\nx = q" + "._b".repeat(n) + "\n",
                "class C:\n  def _b(self): pass\nx = q" + "._b".repeat(n) + "\n",
                "def _b(): pass\nx = " + "lambda _c=_b: ".repeat(n) + "1\n",
                "def _b(): _b\n".repeat(n) + "_b\n",
                "def _b(): _b\nx = [" + "_b, ".repeat(n) + "]\n")) {
            ParseResult r = parse(source);
            assertFalse(r.hasErrors(), () -> r.issues().toString());
            assertEquals(source.contains("q") && !source.contains("class") ? 0 : 1, references(r),
                    source.substring(0, 40));
        }
    }

    @Test
    void aLongModuleNameWithManyImportsFitsInSmallMemory() throws Exception {
        Files.writeString(repo.resolve("a.py"), "from " + "m".repeat(1_000_000) + " import "
                + IntStream.range(0, 3_000).mapToObj(i -> "a" + i).collect(Collectors.joining(",")) + "\n");
        Files.writeString(repo.resolve("ok.py"), "def f(): pass\n");
        String output = scanWithHeap("-Xmx128m");
        assertTrue(output.contains("analyzed=1 partial=true"), output);
        assertTrue(output.contains("path=a.py, reason=Line 1 has a name or reference that is longer"), output);
    }

    /** Every name is short enough here, but each import repeats the module name. */
    @Test
    void theStoredTextOfOneFileIsLimited() throws Exception {
        Files.writeString(repo.resolve("a.py"), "from " + "m".repeat(990) + " import "
                + "a,".repeat(100_000) + "b\n");
        Files.writeString(repo.resolve("ok.py"), "def f(): pass\n");
        String output = scanWithHeap("-Xmx256m");
        assertTrue(output.contains("analyzed=1 partial=true"), output);
        assertTrue(output.contains("reason=The facts of this file need more than 32000000 characters"), output);
    }

    @Test
    void aNameAtTheLimitIsAccepted() {
        assertFalse(parse("def " + "f".repeat(PythonParser.MAX_NAME) + "(): pass\n").hasErrors());
        assertTrue(parse("def " + "f".repeat(PythonParser.MAX_NAME + 1) + "(): pass\n").hasErrors());
    }

    @Test
    void aLocalNameHidesTheOuterOneInNestedScopesOnly() {
        String hidden = """
                def _x(): pass
                def f():
                    g = lambda _x: _x
                    _x = 1
                    return lambda: [_x for a in b]
                """;
        assertEquals(0, references(parse(hidden)));
        assertEquals(1, references(parse(hidden + "def h(): return _x\n")));
        assertEquals(1, references(parse(hidden + "def h():\n    global _x\n    _x = 2\n    return lambda: _x\n")));
    }
}
