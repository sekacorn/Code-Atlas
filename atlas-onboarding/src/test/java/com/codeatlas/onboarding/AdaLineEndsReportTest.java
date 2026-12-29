package com.codeatlas.onboarding;

import com.codeatlas.onboarding.model.OnboardingOptions;
import com.codeatlas.onboarding.model.OnboardingResult;
import com.codeatlas.tools.AtlasToolApi;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The onboarding report of an Ada repository is the same with Linux and with Windows line ends. */
class AdaLineEndsReportTest {

    private interface Writer {
        void write(Path repo) throws IOException;
    }

    enum Fixture {
        MISSION_SYSTEM(MissionSystemFixture::write),
        TWO_ROUTERS(OnboardingEdgeCasesTest::writeTwoRouters),
        MAIN_WITHOUT_BUILD_FILE(OnboardingEdgeCasesTest::writeMainWithoutBuildFile);

        private final Writer writer;

        Fixture(Writer writer) {
            this.writer = writer;
        }
    }

    @TempDir
    Path work;

    @ParameterizedTest
    @EnumSource
    void bothLineEndsGiveTheSameReport(Fixture fixture) throws IOException {
        Path repo = Files.createDirectories(work.resolve("repo"));
        fixture.writer.write(repo);
        String linux = report(repo, "linux");
        try (Stream<Path> files = Files.walk(repo)) {
            for (Path file : files.filter(f -> f.toString().matches(".*\\.(ads|adb|gpr)")).toList()) {
                Files.writeString(file, Files.readString(file).replace("\n", "\r\n"));
            }
        }
        assertEquals(linux, report(repo, "windows"));
    }

    private String report(Path repo, String index) throws IOException {
        var scanned = OnboardingTestSupport.scan(repo, work.resolve(index).resolve("atlas"));
        try (AtlasToolApi api = scanned.api()) {
            OnboardingResult result = new OnboardingService(api, OnboardingOptions.forRepository("repo", "test"),
                    scanned.coverage()).run();
            return (OnboardingReport.toText(result) + OnboardingReport.toJson(result))
                    .replace(scanned.scanId(), "SCAN_ID").replaceAll(" *\\d+ ms", " N ms");
        }
    }
}
