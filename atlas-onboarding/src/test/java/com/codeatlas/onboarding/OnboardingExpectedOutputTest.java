package com.codeatlas.onboarding;

import com.codeatlas.analysis.AnalysisCoverage;
import com.codeatlas.onboarding.model.OnboardingOptions;
import com.codeatlas.onboarding.model.OnboardingResult;
import com.codeatlas.tools.AtlasToolApi;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Locks the complete Java and Ada report, so support for another language cannot
 * change it. A mismatch leaves the actual report in {@code target/actual-output}.
 * Do not replace an expected file only to make this test pass: the difference is a
 * change that users see.
 */
class OnboardingExpectedOutputTest {

    @TempDir
    Path work;

    @ParameterizedTest(name = "{0}, {1} scan")
    @CsvSource({"java,new", "java,reused", "ada,new", "ada,reused", "mixed,new", "mixed,reused"})
    void reportIsUnchanged(String languages, String scan) throws IOException {
        Path repo = work.resolve("mission");
        MissionSystemFixture.write(repo);
        if (languages.equals("java")) {
            delete(repo.resolve("ada"));
        } else if (languages.equals("ada")) {
            delete(repo.resolve("java"));
            delete(repo.resolve("pom.xml"));
        }

        Path index = work.resolve("index").resolve("atlas");
        var scanned = OnboardingTestSupport.scan(repo, index);
        // A reused scan has no exact file counts, so the health stage derives them.
        AnalysisCoverage coverage = scan.equals("new") ? scanned.coverage() : null;
        OnboardingResult result;
        try (AtlasToolApi api = scanned.api()) {
            result = new OnboardingService(api, OnboardingOptions.forRepository("mission", "test"), coverage,
                    OnboardingTestSupport.savedReferences(index)).run();
        }

        Map<String, String> reports = Map.of(
                "json", stable(OnboardingReport.toJson(result), scanned.scanId()),
                "txt", stable(OnboardingReport.toText(result), scanned.scanId()),
                "html", stable(OnboardingReport.toHtml(result, "TIME"), scanned.scanId()));
        Path copies = Files.createDirectories(Path.of("target", "actual-output"));
        for (Map.Entry<String, String> report : reports.entrySet()) {
            Files.writeString(copies.resolve(languages + "-" + scan + "." + report.getKey()), report.getValue());
        }
        for (String format : List.of("json", "txt", "html")) {
            String name = languages + "-" + scan + "." + format;
            assertEquals(expected(name), reports.get(format), name);
        }
    }

    /** Removes what differs between two runs (durations) or between scanner versions (the scan id). */
    private static String stable(String report, String scanId) {
        return report.replace("\r\n", "\n").replace(scanId, "SCAN_ID").replaceAll(" *\\d+ ms", " N ms");
    }

    private static String expected(String name) throws IOException {
        try (InputStream in = OnboardingExpectedOutputTest.class.getResourceAsStream("/expected-output/" + name)) {
            assertNotNull(in, "missing expected output " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
    }

    private static void delete(Path root) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            for (Path p : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(p);
            }
        }
    }
}
