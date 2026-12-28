package com.codeatlas.cli;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A scan stays inside the folder that the user passes. Uses junctions on Windows and symbolic links elsewhere. */
class LinksTest {

    private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");

    @TempDir
    Path temp;

    private Path repo;
    private Path outside;
    private final List<Path> links = new ArrayList<>();

    @BeforeEach
    void repositoryAndAFolderNextToIt() throws IOException {
        repo = Files.createDirectories(temp.resolve("repo"));
        Files.writeString(repo.resolve("A.java"), "public class A { }\n");
        outside = Files.createDirectories(temp.resolve("outside"));
        Files.writeString(outside.resolve("Private.java"), "public class Private { }\n");
    }

    /** JUnit would walk through the links when it deletes the temporary folder. */
    @AfterEach
    void deleteLinks() throws IOException {
        for (Path link : links) {
            Files.deleteIfExists(link);
        }
    }

    /** Links to a folder. A junction needs no special rights on Windows, but a symbolic link does. */
    private void linkFolder(Path link, Path target) throws IOException, InterruptedException {
        links.add(link);
        if (WINDOWS) {
            Process p = new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString())
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            assertEquals(0, p.waitFor(), "mklink failed");
        } else {
            Files.createSymbolicLink(link, target);
        }
        assertTrue(Files.isDirectory(link));
    }

    private void symbolicLink(Path link, Path target) {
        links.add(link);
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | IOException | SecurityException e) {
            Assumptions.assumeFalse(WINDOWS, "this Windows account cannot create symbolic links");
            throw new IllegalStateException(e);
        }
    }

    private String scan(Path folder) throws IOException {
        CliRun run = CliRun.atlas("scan", folder, "--in-memory", "-o", temp.resolve("report"));
        assertEquals(0, run.exit(), run.output());
        return run.output() + Files.readString(temp.resolve("report/report.json"));
    }

    private void assertOnlyTheRepositoryWasRead(String result, String... links) {
        assertTrue(result.contains("\"totalFiles\": 1,"), result);
        assertFalse(result.contains("Private"), result);
        assertTrue(result.contains("\"scanStatus\": \"PARTIAL\""), result);
        assertTrue(result.contains("\"filesNotScanned\": " + links.length + ","), result);
        for (String link : links) {
            assertTrue(result.contains(link + ": it is a link, and links are not followed"), result);
        }
    }

    @Test
    void aLinkToAFolderOutsideIsNotFollowed() throws Exception {
        linkFolder(repo.resolve("linked"), outside);
        assertOnlyTheRepositoryWasRead(scan(repo), "linked");
    }

    @Test
    void aSymbolicLinkToAFolderOrFileOutsideIsNotFollowed() throws Exception {
        symbolicLink(repo.resolve("folder"), outside);
        symbolicLink(repo.resolve("File.java"), outside.resolve("Private.java"));
        assertOnlyTheRepositoryWasRead(scan(repo), "File.java", "folder");
    }

    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void linksThatPointBackDoNotLoop() throws Exception {
        Files.createDirectories(repo.resolve("two/a"));
        linkFolder(repo.resolve("loop"), repo);
        linkFolder(repo.resolve("two/a/back"), repo.resolve("two"));
        linkFolder(repo.resolve("two/b"), repo.resolve("two"));
        assertOnlyTheRepositoryWasRead(scan(repo), "loop", "two/a/back", "two/b");
    }

    @Test
    void theScannedFolderCanBeALink() throws Exception {
        linkFolder(temp.resolve("shortcut"), repo);
        String result = scan(temp.resolve("shortcut"));
        assertTrue(result.contains("\"totalFiles\": 1,"), result);
        assertTrue(result.contains("\"repository\": \"shortcut\""), result);
        assertTrue(result.contains("\"scanStatus\": \"COMPLETE\""), result);
    }

    /** Onboarding shows the current branch, which it reads from the ".git" folder. */
    @Test
    void theBranchNameIsNotReadThroughALink() throws Exception {
        Files.writeString(outside.resolve("HEAD"), "ref: refs/heads/private-branch\n");
        linkFolder(repo.resolve(".git"), outside);
        CliRun run = CliRun.atlas("onboard", repo, "--index", temp.resolve("index/atlas"),
                "--output", temp.resolve("onboarding"));
        assertEquals(0, run.exit(), run.output());
        assertFalse(Files.readString(temp.resolve("onboarding/onboarding-report.json")).contains("private-branch"));
    }
}
