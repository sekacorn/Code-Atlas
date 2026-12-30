package com.codeatlas.core;

import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Whole scans of Ada files that are broken, very large or deeply nested, and of both line ends. */
class AdaDifficultFilesTest {

    private static final Map<String, String> GOOD = Map.of(
            "lib.ads", "package Lib is\n   procedure Put (X : Integer);\nend Lib;\n",
            "main.adb", "with Lib;\nprocedure Main is\n   package L renames Lib;\n   use L;\nbegin\n   if True then\n"
                    + "      L.Put (1);\n   end if;\nend Main;\n");

    @TempDir
    Path work;

    @Test
    void bothLineEndsGiveTheSameModel() throws IOException {
        Path linux = work.resolve("linux/project");
        Path windows = work.resolve("windows/project");
        for (Map.Entry<String, String> file : GOOD.entrySet()) {
            write(linux, file.getKey(), file.getValue());
            write(windows, file.getKey(), file.getValue().replace("\n", "\r\n"));
        }
        assertEquals(facts(scan(linux)), facts(scan(windows)));
    }

    @Test
    @Timeout(60)
    void difficultFilesDoNotStopTheScan() throws IOException {
        for (Map.Entry<String, String> file : GOOD.entrySet()) {
            write(work, file.getKey(), file.getValue());
        }
        write(work, "bad/open.adb", "package body Open is\n   procedure A is (\n   procedure B is new");
        write(work, "bad/ends.adb", "end;\nend X;\nend if;\n".repeat(2_000));
        write(work, "bad/quotes.adb", "procedure Q is\n   S : String := \"abc;\nbegin\n   Put ('\"');\n");
        write(work, "bad/empty.adb", "");
        Files.write(work.resolve("bad/bytes.adb"), new byte[]{0, 1, 2, (byte) 0xFF, (byte) 0xFE, 'i', 's', 0, '"'});
        // Each clause and renaming depends on the ones before it, and none has an answer.
        write(work, "bad/uses.adb", "procedure Uses is\n" + lines(3_000, i -> "   use U" + i + ";\n")
                + lines(3_000, i -> "   package R" + i + " renames R" + (i + 1) + ".X;\n") + "begin\n"
                + lines(3_000, i -> "   U" + i + ".R" + i + ".Go (1);\n") + "end Uses;\n");
        write(work, "bad/known.adb", lines(1_000, i -> "with Out" + i + "; use Out" + i + ";\n") + "procedure Known is\nbegin\n"
                + lines(3_000, i -> "   N" + i + ".Go (1);\n") + "end Known;\n");
        write(work, "bad/deep.adb", lines(1_000, i -> "procedure P" + i + " is\n") + "begin\n"
                + lines(1_000, i -> "   Q" + i + ".Go (1);\n") + lines(1_000, i -> "end P" + (999 - i) + ";\nbegin null;\n"));
        write(work, "bad/large.adb", "package body Large is\n" + lines(10_000, i -> "   procedure P" + i
                + " (X : Integer) is\n   begin\n      if X > 1 then\n         Lib.Put (X);\n      end if;\n   end P" + i + ";\n")
                + "end Large;\n");

        PipelineResult result = scan(work);

        List<String> links = result.model().relationships().stream()
                .filter(r -> r.resolved() && r.location().filter(l -> l.filePath().equals("main.adb")).isPresent())
                .filter(r -> r.kind() != RelationshipKind.CONTAINS && r.kind() != RelationshipKind.INVOKES)
                .map(r -> r.kind() + " " + r.toId()).sorted().toList();
        assertEquals(List.of("CALLS ada:procedure:Lib.Put(Integer)", "IMPORTS ada:package:Lib",
                "IMPORTS ada:package:Lib", "RENAMES ada:package:Lib"), links);
        assertTrue(result.model().entity("ada:procedure:Large.P9999(Integer)").isPresent());
        assertEquals("2", result.model().entity("ada:procedure:Large.P9999(Integer)").orElseThrow()
                .attribute("cyclomaticComplexity").orElseThrow());
    }

    private static String lines(int count, java.util.function.IntFunction<String> line) {
        return IntStream.range(0, count).mapToObj(line).collect(Collectors.joining());
    }

    private static void write(Path root, String file, String text) throws IOException {
        Path path = root.resolve(file);
        Files.createDirectories(path.getParent());
        Files.write(path, text.getBytes(StandardCharsets.UTF_8));
    }

    private static PipelineResult scan(Path root) {
        return CodeAtlasPipeline.withDiscoveredParsers().run(root, PipelineConfig.defaults());
    }

    /** All entities and relationships. Only the hash of a file may differ. */
    private static List<String> facts(PipelineResult result) {
        return Stream.concat(
                result.model().entities().stream().map(e -> e.id() + " " + e.location().map(Object::toString).orElse("") + " "
                        + e.attributes().entrySet().stream().filter(a -> !a.getKey().equals("fileHash"))
                        .map(Object::toString).sorted().toList()),
                result.model().relationships().stream().map(AdaDifficultFilesTest::fact)).sorted().toList();
    }

    private static String fact(Relationship r) {
        return r.kind() + " " + r.fromId() + " " + r.toId() + " " + r.resolved() + " "
                + r.location().map(Object::toString).orElse("") + " "
                + r.attributes().entrySet().stream().map(Object::toString).sorted().toList();
    }
}
