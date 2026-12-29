package com.codeatlas.cli;

import com.codeatlas.scanner.ScanOptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every command that scans must use the hardened limits. */
class HardenedLimitsTest {

    private static final String REASON = "large.sql: it has 5000000 bytes, and the limit is "
            + ScanOptions.HARDENED_MAX_FILE_SIZE_BYTES;

    @TempDir
    Path temp;

    private Path repo;

    /** The large file is over the hardened limit, but not over the usual one. */
    @BeforeEach
    void repositoryWithALargeFile() throws IOException {
        repo = Files.createDirectories(temp.resolve("repo"));
        Files.writeString(repo.resolve("A.java"), "public class A { }\n");
        Files.writeString(repo.resolve("large.sql"), "-".repeat(5_000_000));
    }

    private String onboard(String... options) throws IOException {
        Object[] args = new Object[options.length + 6];
        System.arraycopy(options, 0, args, 0, options.length);
        Object[] rest = {"onboard", repo, "--index", temp.resolve("index/atlas"), "--output", temp.resolve("onboarding")};
        System.arraycopy(rest, 0, args, options.length, rest.length);
        CliRun run = CliRun.atlas(args);
        assertEquals(0, run.exit(), run.output());
        return Files.readString(temp.resolve("onboarding/onboarding-report.json"));
    }

    @Test
    void onboardUsesTheHardenedLimits() throws IOException {
        assertTrue(onboard("--hardened").contains(REASON));
    }

    @Test
    void onboardWithoutHardenedModeReadsTheFile() throws IOException {
        assertFalse(onboard().contains("large.sql: "));
    }

    @Test
    void scanUsesTheHardenedLimits() {
        CliRun run = CliRun.atlas("--hardened", "scan", repo, "--in-memory", "-o", temp.resolve("report"));
        assertTrue(run.output().contains(REASON), run.output());
    }
}
