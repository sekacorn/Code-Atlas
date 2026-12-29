package com.codeatlas.onboarding;

import com.codeatlas.analysis.AnalysisCoverage;
import com.codeatlas.onboarding.model.OnboardingOptions;
import com.codeatlas.onboarding.model.ScanHealthSummary;
import com.codeatlas.tools.AtlasToolApi;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** What decides the scan health: files that failed or were skipped, but not a low link rate. */
class ScanHealthTest {

    private static final String OUTSIDE_CODE = "Code Atlas reads only this repository, so it cannot link "
            + "references to code outside it, such as standard and third-party libraries.";

    @TempDir
    Path work;

    private ScanHealthSummary health(String language, int sourceFiles, AnalysisCoverage coverage) throws IOException {
        List<String> facts = new ArrayList<>();
        for (int i = 0; i < sourceFiles; i++) {
            facts.add("file\ta" + i + ".x\t" + language);
            facts.add("module\ta" + i + "\ta" + i + ".x");
        }
        try (AtlasToolApi api = PythonFacts.index(Files.createTempDirectory(work, "i"), facts)) {
            return new OnboardingService(api, OnboardingOptions.forRepository("repo", "test"), coverage)
                    .run().scanHealth();
        }
    }

    private static AnalysisCoverage coverage(int files, int failed, int resolved, int unresolved) {
        return new AnalysisCoverage(files, files - failed, 0, failed, 0, 0, 0, resolved, unresolved, 0);
    }

    private static List<String> warnings(ScanHealthSummary health) {
        return health.reasons().stream().filter(r -> r.startsWith("WARNING")).toList();
    }

    @ParameterizedTest
    @ValueSource(strings = {"java", "ada"})
    void aLowLinkRateIsExplainedAndDoesNotMakeTheScanPoor(String language) throws IOException {
        ScanHealthSummary health = health(language, 20, coverage(100, 0, 200, 800));
        assertEquals(ScanHealthSummary.PARTIAL, health.status());
        assertEquals(List.of("20% of references resolved", OUTSIDE_CODE, "800 unresolved reference(s)"),
                health.reasons());
    }

    @ParameterizedTest
    @ValueSource(strings = {"java", "ada", "python"})
    void failedFilesDecideTheStatus(String language) throws IOException {
        assertEquals(ScanHealthSummary.HEALTHY, health(language, 20, coverage(100, 0, 10, 0)).status());
        assertEquals(ScanHealthSummary.PARTIAL, health(language, 20, coverage(100, 25, 10, 0)).status());
        assertEquals(ScanHealthSummary.POOR, health(language, 20, coverage(100, 26, 10, 0)).status());
    }

    @ParameterizedTest
    @ValueSource(strings = {"java", "ada", "python"})
    void aVeryLowLinkRateGivesAWarning(String language) throws IOException {
        ScanHealthSummary health = health(language, 20, coverage(100, 0, 9, 91));
        assertEquals(List.of("WARNING: Code Atlas may not have read this code correctly, "
                + "because it linked only 9% of the references."), warnings(health));
        assertEquals(ScanHealthSummary.PARTIAL, health.status());
        assertEquals(List.of(), warnings(health(language, 20, coverage(100, 0, 10, 90))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"java", "ada", "python"})
    void aVerySmallRepositoryGivesNoWarning(String language) throws IOException {
        assertEquals(List.of(), warnings(health(language, 20, coverage(100, 0, 0, 99))));
        assertEquals(List.of(), warnings(health(language, 19, coverage(100, 0, 50, 950))));
    }
}
