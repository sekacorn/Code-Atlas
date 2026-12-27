package com.codeatlas.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A very large pyproject.toml must fail on its own and leave the rest of the scan complete. */
class LargeProjectFileTest {

    private static final int LIMIT = 1024 * 1024;

    @TempDir
    Path repo;

    private void write(String path, String content) throws IOException {
        Path file = repo.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static String dependencies(int bytes) {
        String start = "[project]\nname = \"x\"\ndependencies = [";
        return start + "\"a\",".repeat((bytes - start.length() - 2) / 4) + "]\n";
    }

    /** Scans in a JVM with little memory and returns what the main method below printed. */
    private String scanWithHeap(String heap) throws IOException, InterruptedException {
        Path log = Files.createTempFile("scan", ".log");
        try {
            Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    heap, "-cp", System.getProperty("java.class.path"),
                    LargeProjectFileTest.class.getName(), repo.toString())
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
    @Timeout(120)
    void aFileOverTheLimitIsNotReadIntoMemory() throws Exception {
        write("pyproject.toml", dependencies(8_000_000));
        write("Ok.java", "class Ok { }\n");
        String output = scanWithHeap("-Xmx128m");
        assertTrue(output.contains("analyzed=1 partial=true"), output);
        assertTrue(output.contains("path=pyproject.toml, reason=pyproject.toml was not read: it has "), output);
    }

    /** Eight files at once need more memory than this JVM has; one at a time they fit. */
    @Test
    @Timeout(120)
    void filesJustBelowTheLimitAreParsedOneAtATime() throws Exception {
        for (int i = 0; i < 8; i++) {
            write("p" + i + "/pyproject.toml", dependencies(LIMIT));
        }
        String output = scanWithHeap("-Xmx400m");
        assertTrue(output.contains("analyzed=8 "), output);
    }

    @Test
    void theLimitIsExact() throws IOException {
        String text = "[project]\nname = \"x\"\n#";
        write("a/pyproject.toml", text + "x".repeat(LIMIT - text.length()));
        write("b/pyproject.toml", text + "x".repeat(LIMIT - text.length() + 1));
        PipelineResult result = CodeAtlasPipeline.withDiscoveredParsers().run(repo, PipelineConfig.defaults());
        assertEquals(List.of(new FileFailure("b/pyproject.toml",
                "pyproject.toml was not read: it has 1048577 bytes, and the limit is 1048576")), result.failures());
        assertEquals("true", result.model().entity("project:b/pyproject.toml").orElseThrow()
                .attributes().get("tooLarge"));
    }

    @Test
    void aReasonIsOneSafeLine() {
        FileFailure failure = new FileFailure("a\u001b[2J.py", "one\r\ntwo\u202e\u009b31m " + "x".repeat(400));
        assertEquals("a [2J.py", failure.path());
        assertTrue(failure.reason().startsWith("one two 31m xxx"), failure.reason());
        assertEquals(303, failure.reason().length());
    }
}
