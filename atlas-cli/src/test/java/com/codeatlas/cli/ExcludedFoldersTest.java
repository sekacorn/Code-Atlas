package com.codeatlas.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Output folders are skipped, but a source folder that has the same name is not. */
class ExcludedFoldersTest {

    @TempDir
    Path temp;

    private int number;

    private void type(String folder) throws IOException {
        Path dir = Files.createDirectories(temp.resolve("repo").resolve(folder));
        Files.writeString(dir.resolve("T" + number + ".java"), "public class T" + number++ + " { }\n");
    }

    private CliRun scan(Path repository) {
        return CliRun.atlas("scan", repository, "--in-memory", "-o", temp.resolve("report"));
    }

    private String json() throws IOException {
        return Files.readString(temp.resolve("report/report.json"));
    }

    @Test
    void foldersInASourceTreeAreScanned() throws IOException {
        type("src/main/java/x/build");
        type("src/bin");
        type("module/src/main/java/x/target/out/dist/obj");
        CliRun run = scan(temp.resolve("repo"));
        assertEquals(0, run.exit(), run.output());
        assertTrue(json().contains("\"totalFiles\": 3,"), json());
        assertFalse(run.output().contains("excluded"), run.output());
        assertFalse(json().contains("excludedFolders"), json());
    }

    /** "atlas scan project/src" must find the same files. */
    @Test
    void theScannedFolderCanBeTheSourceFolder() throws IOException {
        type("src/bin");
        CliRun run = scan(temp.resolve("repo/src"));
        assertTrue(json().contains("\"totalFiles\": 1,"), run.output());
    }

    @Test
    void outputFoldersAreSkippedAndListedAndTheScanStaysComplete() throws IOException {
        type("app");
        type("build");
        type("module/target");
        type("module/bin");
        type("web/node_modules/a");
        type("src/web/node_modules/a");
        type("src/tool/.venv/lib");
        // The build file next to it shows that this is the output of a module below "src".
        type("src/tool/target");
        Files.writeString(temp.resolve("repo/src/tool/pom.xml"), "<project><artifactId>tool</artifactId></project>\n");
        type(".git/hooks");
        CliRun run = scan(temp.resolve("repo"));
        assertEquals(0, run.exit(), run.output());
        assertTrue(json().contains("\"totalFiles\": 2,"), json());
        assertTrue(json().contains("\"excludedFolders\": [\"build\", \"module/bin\", \"module/target\", "
                + "\"src/tool/.venv\", \"src/tool/target\", \"src/web/node_modules\", \"web/node_modules\"]"), json());
        assertTrue(run.output().contains("Folders excluded by name:"), run.output());
        assertTrue(run.output().contains("module/target"), run.output());
        assertTrue(run.output().contains("COMPLETE"), run.output());
        assertTrue(json().contains("\"scanStatus\": \"COMPLETE\""), json());
        assertTrue(Files.readString(temp.resolve("report/report.html")).contains("module/target"));
    }
}
