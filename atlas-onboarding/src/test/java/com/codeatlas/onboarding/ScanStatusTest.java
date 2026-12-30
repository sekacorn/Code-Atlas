package com.codeatlas.onboarding;

import com.codeatlas.analysis.AnalysisCoverage;
import com.codeatlas.onboarding.model.OnboardingOptions;
import com.codeatlas.tools.AtlasToolApi;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The sentences that tell a reader what the scan read, what failed and what the link rate means. */
class ScanStatusTest {

    private static final String OUTSIDE = "Code outside this repository, such as libraries, cannot be linked.";

    @TempDir
    Path work;

    private ScanStatus status(int resolved, int unresolved, List<String> facts) throws IOException {
        try (AtlasToolApi api = PythonFacts.index(Files.createTempDirectory(work, "i"), facts)) {
            AnalysisCoverage coverage = new AnalysisCoverage(9, 9, 0, 0, 0, -1, 0, resolved, unresolved, 0);
            return ScanStatus.of(api, new OnboardingService(api, OnboardingOptions.forRepository("repo", "test"),
                    coverage).run().scanHealth());
        }
    }

    private static List<String> read(String language, int files) {
        List<String> facts = new ArrayList<>();
        for (int i = 0; i < files; i++) {
            facts.add("file\t" + language + i + ".x\t" + language);
            facts.add("module\t" + language + i + "\t" + language + i + ".x");
        }
        return facts;
    }

    private static List<String> and(List<String> facts, String... more) {
        List<String> all = new ArrayList<>(facts);
        all.addAll(List.of(more));
        return all;
    }

    @Test
    void aCompleteScanSaysSoAndExplainsTheLinkRate() throws IOException {
        ScanStatus java = status(20, 80, read("java", 50));
        assertEquals("All 50 Java files were read. No file failed.", java.files());
        assertEquals("20% of references are linked. " + OUTSIDE, java.links());
        assertFalse(java.needsAttention());

        ScanStatus python = status(48, 52, read("python", 3));
        assertEquals("All 3 Python files were read. No file failed.", python.files());
        assertEquals("48% of references are linked. A low rate is normal for Python, because its code usually "
                + "does not name the type of an object.", python.links());
    }

    @Test
    void bothLanguagesOfAMixedRepositoryAreNamed() throws IOException {
        ScanStatus status = status(5, 5, and(read("ada", 1), read("java", 2).toArray(String[]::new)));
        assertEquals("All 2 Java files were read, and the only Ada file was read. No file failed.", status.files());
        assertEquals("50% of references are linked. " + OUTSIDE, status.links());
    }

    @Test
    void failedFilesAreNamed() throws IOException {
        ScanStatus one = status(1, 1, and(read("java", 2), "failed\tjava1.x"));
        assertEquals("1 of 2 Java files were read completely. 1 file failed: java1.x.", one.files());
        assertTrue(one.needsAttention());

        ScanStatus five = status(1, 1, and(read("ada", 6), "failed\tada0.x", "failed\tada1.x", "unreadable\tada2.x",
                "failed\tada3.x", "failed\tada4.x"));
        assertEquals("1 of 6 Ada files were read completely. 5 files failed: ada0.x, ada1.x, ada2.x and 2 more.",
                five.files());
        assertEquals(Map.of(), five.notAnalyzed());
    }

    @Test
    void aBuildWithoutThePythonParserSaysWhatToDo() throws IOException {
        ScanStatus status = status(0, 0, List.of("file\ta.py\tpython", "file\tb.py\tpython"));
        assertEquals("None of the 2 Python files was read. No file failed.", status.files());
        assertEquals("The edition of Code Atlas that made this scan cannot read Python. "
                + "Use the download with 'with-python' in its name, then scan the repository again.", status.links());
        assertTrue(status.needsAttention());
    }

    @Test
    void aVeryLowLinkRateIsAWarning() throws IOException {
        ScanStatus status = status(5, 95, read("java", 20));
        assertEquals("5% of references are linked. This is very low, so Code Atlas may not have read this code "
                + "correctly.", status.links());
        assertTrue(status.needsAttention());
    }

    @Test
    void filesOfOtherTypesAreCountedAndFilesThatWereNotScannedAreMentioned() throws IOException {
        ScanStatus status = status(1, 0, and(read("java", 1), "file\ta.md\tmarkdown", "file\tb.md\tmarkdown",
                "file\tc.png\tunknown", "unreadable\tc.png",
                "gap\tFILES_NOT_SCANNED\t1 file(s) or folder(s) not scanned: big.java: it is too large"));
        assertEquals("The only Java file was read. No file failed. Some files were not scanned.", status.files());
        assertEquals("100% of references are linked.", status.links());
        assertEquals(Map.of("markdown", 2, "unknown", 1), status.notAnalyzed());
        assertEquals(List.of("1 file(s) or folder(s) not scanned: big.java: it is too large"), status.problems());
    }

    @Test
    void aRepositoryWithoutAKnownLanguageHasAStatusToo() throws IOException {
        ScanStatus status = status(0, 0, List.of("file\ta.md\tmarkdown"));
        assertEquals("0 of 1 files were read. No file failed.", status.files());
        assertEquals("The scan found no references to link.", status.links());
    }

    @Test
    void theStatusNeverUsesTheWordsOfTheHealthSummaryAlone() throws IOException {
        for (String language : List.of("java", "ada", "python")) {
            ScanStatus status = status(1, 3, read(language, 2));
            assertFalse((status.files() + status.links()).matches(".*(PARTIAL|POOR|HEALTHY|FAILED).*"), language);
        }
    }
}
