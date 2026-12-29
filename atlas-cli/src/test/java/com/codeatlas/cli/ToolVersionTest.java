package com.codeatlas.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The tool shows the version of the Maven build. */
class ToolVersionTest {

    private static String versionInTheBuildFile() throws IOException {
        var version = Pattern.compile("<artifactId>code-atlas</artifactId>\\s*<version>([^<]+)</version>")
                .matcher(Files.readString(Path.of("pom.xml")));
        assertTrue(version.find());
        return "Code Atlas " + version.group(1);
    }

    @Test
    void theVersionOptionPrintsTheVersionOfTheBuild() throws IOException {
        CliRun run = CliRun.atlas("--version");
        assertEquals(0, run.exit());
        assertEquals(versionInTheBuildFile(), run.output().strip());
    }

    @Test
    void theOnboardingReportNamesTheVersionOfTheBuild(@TempDir Path temp) throws IOException {
        Path repo = Files.createDirectories(temp.resolve("repo"));
        Files.writeString(repo.resolve("App.java"), "class App { }\n");
        CliRun run = CliRun.atlas("onboard", repo, "--index", temp.resolve("index/atlas"),
                "--output", temp.resolve("report"));
        assertEquals(0, run.exit(), run.output());
        String json = Files.readString(temp.resolve("report/onboarding-report.json"));
        assertTrue(json.contains("\"toolVersion\": \"" + versionInTheBuildFile() + "\""), json);
    }
}
