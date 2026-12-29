package com.codeatlas.cli;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A file that is not scanned must be visible in every result, and the scan must be PARTIAL. */
class SkippedFilesTest {

    private static final int DEFAULT_LIMIT = 8 * 1024 * 1024;

    @TempDir
    Path temp;

    private Path repo;

    @BeforeEach
    void completeRepository() throws IOException {
        repo = Files.createDirectories(temp.resolve("repo"));
        Files.writeString(repo.resolve("A.java"), "public class A { }\n");
    }

    private CliRun scan(Object... options) {
        Object[] args = new Object[options.length + 5];
        args[0] = "scan";
        args[1] = repo;
        args[2] = "--in-memory";
        args[3] = "-o";
        args[4] = temp.resolve("report");
        System.arraycopy(options, 0, args, 5, options.length);
        return CliRun.atlas(args);
    }

    private CliRun onboard(String mode) {
        return CliRun.atlas("onboard", repo, "--index", temp.resolve("index/atlas"),
                "--output", temp.resolve(mode));
    }

    @Test
    void aScanWithNoSkippedFileIsComplete() throws IOException {
        CliRun run = scan();
        assertEquals(0, run.exit(), run.output());
        assertTrue(run.output().contains("COMPLETE"), run.output());
        assertFalse(run.output().contains("not scanned"), run.output());
        assertFalse(Files.readString(temp.resolve("report/report.json")).contains("otScanned"));
    }

    @Test
    void aScanNamesAFileOverTheSizeLimit() throws IOException {
        Files.writeString(repo.resolve("large.sql"), "-".repeat(2_000));
        CliRun run = scan("--max-file-bytes", 1_000);
        assertEquals(0, run.exit(), run.output());
        assertTrue(run.output().contains("PARTIAL"), run.output());
        String reason = "large.sql: it has 2000 bytes, and the limit is 1000";
        assertTrue(run.output().contains(reason), run.output());

        String json = Files.readString(temp.resolve("report/report.json"));
        assertTrue(json.contains("\"scanStatus\": \"PARTIAL\""), json);
        assertTrue(json.contains("\"filesNotScanned\": 1"), json);
        assertTrue(json.contains(reason), json);
        String html = Files.readString(temp.resolve("report/report.html"));
        assertTrue(html.contains(reason), html);
    }

    @Test
    void atMostTenFilesAreNamed() throws IOException {
        for (int i = 10; i < 22; i++) {
            Files.writeString(repo.resolve("large" + i + ".sql"), "-".repeat(2_000));
        }
        CliRun run = scan("--max-file-bytes", 1_000);
        assertTrue(run.output().contains("large19.sql"), run.output());
        assertFalse(run.output().contains("large20.sql"), run.output());
        assertTrue(run.output().contains("... and 2 more"), run.output());
        String json = Files.readString(temp.resolve("report/report.json"));
        assertTrue(json.contains("\"filesNotScanned\": 12"), json);
        assertFalse(json.contains("large20.sql"), json);
    }

    /** The second run reuses the saved scan, which must still know about the file. */
    @Test
    void onboardingNamesTheFileInANewAndInAReusedScan() throws IOException {
        assertEquals(0, onboard("complete").exit());
        String complete = Files.readString(temp.resolve("complete/onboarding-report.json"));
        assertTrue(complete.contains("\"status\": \"HEALTHY\""), complete);

        Files.delete(temp.resolve("index/atlas.mv.db"));
        Files.writeString(repo.resolve("large.sql"), "-".repeat(DEFAULT_LIMIT + 1));
        String reason = "large.sql: it has 8388609 bytes, and the limit is 8388608";
        for (String mode : new String[] {"new", "reused"}) {
            CliRun run = onboard(mode);
            assertEquals(0, run.exit(), run.output());
            assertEquals(mode.equals("reused"), run.output().contains("Reusing the latest"), run.output());
            assertTrue(run.output().contains(reason), run.output());
            assertFalse(run.output().contains(" complete; "), run.output());
            String json = Files.readString(temp.resolve(mode + "/onboarding-report.json"));
            assertTrue(json.contains("\"scanHealth\": {\"status\": \"PARTIAL\""), json);
            assertTrue(json.contains(reason), json);
        }
    }

    /** The saved scan must also remember files that were read but not understood. */
    @Test
    void aReusedScanKnowsTheFilesThatWereNotAnalyzed() throws IOException {
        Files.writeString(repo.resolve("Broken.java"), "class Broken { void m( }\n");
        Files.write(repo.resolve("Wide.java"), "class Wide { }\n".getBytes(StandardCharsets.UTF_16));
        for (String mode : new String[] {"new", "reused"}) {
            CliRun run = onboard(mode);
            assertEquals(mode.equals("reused"), run.output().contains("Reusing the latest"), run.output());
            String json = Files.readString(temp.resolve(mode + "/onboarding-report.json"));
            assertFalse(json.contains("\"scanHealth\": {\"status\": \"HEALTHY\""), json);
            assertTrue(json.contains("Broken.java: "), json);
            assertTrue(json.contains("Wide.java: it is not readable as text"), json);
        }
    }
}
