package com.codeatlas.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Scans a repository in a new JVM with little memory, and fails when the scan takes too long. */
final class ScanInSmallJvm {

    private ScanInSmallJvm() {
    }

    /** Returns everything that the scan printed. */
    static String scan(Path repository, String heap) throws IOException, InterruptedException {
        Path log = Files.createTempFile("scan", ".log");
        try {
            Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    heap, "-cp", System.getProperty("java.class.path"),
                    ScanInSmallJvm.class.getName(), repository.toString())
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
        result.failures().forEach(f -> System.out.println("failed: " + f.path()));
    }
}
