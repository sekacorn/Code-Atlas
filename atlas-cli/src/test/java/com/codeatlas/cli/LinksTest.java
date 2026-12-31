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

    private void linkFolder(Path link, Path target) throws IOException, InterruptedException {
        links.add(link);
        linkToFolder(link, target);
    }

    /** Links to a folder. A junction needs no special rights on Windows, but a symbolic link does. */
    static void linkToFolder(Path link, Path target) throws IOException, InterruptedException {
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

    /** Each problem is the path of a link, and the reason why it makes the scan partial. */
    private void assertPartial(String result, int files, String... problems) {
        assertTrue(result.contains("\"totalFiles\": " + files + ","), result);
        assertFalse(result.contains("Private"), result);
        assertTrue(result.contains("\"scanStatus\": \"PARTIAL\""), result);
        assertTrue(result.contains("\"filesNotScanned\": " + problems.length + ","), result);
        for (String problem : problems) {
            assertTrue(result.contains(problem), problem + " is missing in " + result);
        }
    }

    /** Each link has the form "link -> target". */
    private void assertComplete(String result, int files, String... links) {
        assertTrue(result.contains("\"totalFiles\": " + files + ","), result);
        assertTrue(result.contains("\"scanStatus\": \"COMPLETE\""), result);
        assertFalse(result.contains("notScanned"), result);
        assertTrue(result.contains("\"linksToScannedFiles\": [\"" + String.join("\", \"", links) + "\"]"), result);
        for (String link : links) {
            assertTrue(result.contains("    " + link + System.lineSeparator()), "not printed: " + link);
        }
    }

    private void folderWithAFile(String name) throws IOException {
        Files.writeString(Files.createDirectories(repo.resolve(name)).resolve("B.java"), "public class B { }\n");
    }

    @Test
    void linksToAScannedFolderAreInformation() throws Exception {
        folderWithAFile("module/code");
        linkFolder(repo.resolve("first"), repo.resolve("module"));
        linkFolder(repo.resolve("second"), repo.resolve("module/code"));
        assertComplete(scan(repo), 2, "first -> module", "second -> module/code");
        assertTrue(Files.readString(temp.resolve("report/report.html")).contains("first -&gt; module"));

        CliRun onboard = CliRun.atlas("onboard", repo, "--index", temp.resolve("index/atlas"),
                "--output", temp.resolve("onboarding"));
        assertEquals(0, onboard.exit(), onboard.output());
        assertFalse(onboard.output().contains("not scanned"), onboard.output());
    }

    @Test
    void symbolicLinksToScannedFilesAreInformation() throws Exception {
        folderWithAFile("module");
        symbolicLink(repo.resolve("Copy.java"), repo.resolve("A.java"));
        symbolicLink(repo.resolve("Link.java"), repo.resolve("Copy.java"));
        symbolicLink(repo.resolve("folder"), Path.of("module"));
        assertComplete(scan(repo), 2, "Copy.java -> A.java", "Link.java -> A.java", "folder -> module");
    }

    @Test
    void aLinkToAFolderOutsideMakesTheScanPartial() throws Exception {
        linkFolder(repo.resolve("linked"), outside);
        assertPartial(scan(repo), 1, "linked: it is a link to a place outside the repository");
    }

    /** The folder next to the repository has a name that starts with the name of the repository. */
    @Test
    void aFolderWithASimilarNameIsOutside() throws Exception {
        Path similar = Files.createDirectories(temp.resolve("repo-private"));
        Files.writeString(similar.resolve("Private.java"), "public class Private { }\n");
        linkFolder(repo.resolve("linked"), similar);
        assertPartial(scan(repo), 1, "linked: it is a link to a place outside the repository");
    }

    @Test
    void symbolicLinksToPlacesOutsideMakeTheScanPartial() throws Exception {
        symbolicLink(repo.resolve("folder"), outside);
        symbolicLink(repo.resolve("File.java"), outside.resolve("Private.java"));
        symbolicLink(repo.resolve("Second.java"), repo.resolve("File.java"));
        String reason = ": it is a link to a place outside the repository";
        assertPartial(scan(repo), 1, "File.java" + reason, "Second.java" + reason, "folder" + reason);
    }

    @Test
    void aBrokenLinkMakesTheScanPartial() throws Exception {
        Path target = Files.createDirectories(repo.resolve("removed"));
        linkFolder(repo.resolve("broken"), target);
        Files.delete(target);
        assertPartial(scan(repo), 1, "broken: it ");
    }

    @Test
    void brokenSymbolicLinksMakeTheScanPartial() throws Exception {
        symbolicLink(repo.resolve("Broken.java"), repo.resolve("Missing.java"));
        symbolicLink(repo.resolve("Self.java"), repo.resolve("Self.java"));
        String reason = ": it is a link to a place that does not exist or cannot be opened";
        assertPartial(scan(repo), 1, "Broken.java" + reason, "Self.java" + reason);
    }

    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void linksThatLoopMakeTheScanPartial() throws Exception {
        folderWithAFile("two/a");
        linkFolder(repo.resolve("loop"), repo);
        linkFolder(repo.resolve("two/a/back"), repo.resolve("two"));
        linkFolder(repo.resolve("two/b"), repo.resolve("two"));
        String reason = ": it is a link that leads into a loop";
        assertPartial(scan(repo), 2, "loop" + reason, "two/a/back" + reason, "two/b" + reason);
    }

    /** No link points to a folder above it, but together they lead back. */
    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void foldersThatLinkToEachOtherMakeTheScanPartial() throws Exception {
        folderWithAFile("x/deep");
        folderWithAFile("y/deep");
        folderWithAFile("z");
        linkFolder(repo.resolve("x/deep/toY"), repo.resolve("y"));
        linkFolder(repo.resolve("y/deep/toX"), repo.resolve("x"));
        linkFolder(repo.resolve("x/toZ"), repo.resolve("z"));
        String reason = ": it is a link that leads into a loop";
        String result = scan(repo);
        assertPartial(result, 4, "x/deep/toY" + reason, "y/deep/toX" + reason);
        assertTrue(result.contains("\"linksToScannedFiles\": [\"x/toZ -> z\"]"), result);
    }

    @Test
    void aLinkToAnExcludedFolderMakesTheScanPartial() throws Exception {
        folderWithAFile("build/generated");
        linkFolder(repo.resolve("generated"), repo.resolve("build/generated"));
        assertPartial(scan(repo), 1, "generated: it is a link to a place that was not scanned");
    }

    @Test
    void aSymbolicLinkToAFileOverTheLimitMakesTheScanPartial() throws Exception {
        Files.writeString(repo.resolve("large.sql"), "-".repeat(9_000_000));
        symbolicLink(repo.resolve("link.sql"), repo.resolve("large.sql"));
        assertPartial(scan(repo), 1, "large.sql: it has 9000000 bytes",
                "link.sql: it is a link to a place that was not scanned");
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

    /** Git writes one short line. Anything else is no branch name, and a large file must not fill the memory. */
    @Test
    void anUnusualBranchFileIsIgnored() throws Exception {
        Path head = Files.createDirectories(repo.resolve(".git")).resolve("HEAD");
        String line = "ref: refs/heads/main-branch";
        for (String content : List.of(line, line + "\n", line + "x".repeat(5_000_000), line + "\nsecond line\n",
                line + "\u0007", "ref: refs/heads/\n", "")) {
            Files.writeString(head, content);
            CliRun run = CliRun.atlas("onboard", repo, "--index", temp.resolve("index/atlas"),
                    "--output", temp.resolve("onboarding"));
            assertEquals(0, run.exit(), run.output());
            assertEquals(content.strip().equals(line),
                    Files.readString(temp.resolve("onboarding/onboarding-report.json")).contains("main-branch"),
                    "length " + content.length());
        }
    }
}
