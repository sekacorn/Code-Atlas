package com.codeatlas.scanner;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RepositoryScannerTest {

    private final List<Path> links = new ArrayList<>();

    /** JUnit would walk through the links when it deletes the temporary folder. */
    @AfterEach
    void deleteLinks() throws IOException {
        for (Path link : links) {
            Files.deleteIfExists(link);
        }
    }

    @Test
    void detectsLanguagesAndAppliesExclusions(@TempDir Path root) throws IOException {
        Files.writeString(root.resolve("Main.java"), "class Main {}");
        Files.createDirectories(root.resolve("pkg"));
        Files.writeString(root.resolve("pkg/util.adb"), "package body Util is end Util;");
        Files.writeString(root.resolve("app.yaml"), "server: 8080");

        // Excluded directory content must not appear.
        Files.createDirectories(root.resolve("target"));
        Files.writeString(root.resolve("target/Generated.java"), "class Generated {}");

        ScanResult result = new RepositoryScanner().scan(root, ScanOptions.defaults());

        assertEquals(3, result.fileCount(), "excluded 'target' must be skipped");
        Map<String, Integer> byLang = result.filesByLanguage();
        assertEquals(1, byLang.get("java"));
        assertEquals(1, byLang.get("ada"));
        assertEquals(1, byLang.get("yaml"));

        assertTrue(result.files().stream().allMatch(f -> f.contentHash().length() == 64),
                "SHA-256 hash should be 64 hex chars");
        assertFalse(result.files().stream()
                .anyMatch(f -> f.relativePath().contains("target")));
    }

    @Test
    void skipsPythonEnvironmentsAndCaches(@TempDir Path root) throws IOException {
        Files.writeString(root.resolve("app.py"), "pass");
        for (String dir : new String[]{".venv/Lib", "venv/lib", ".tox/py", "vendor/site-packages", "pkg/__pycache__"}) {
            Files.createDirectories(root.resolve(dir));
            Files.writeString(root.resolve(dir).resolve("dep.py"), "pass");
        }

        ScanResult result = new RepositoryScanner().scan(root, ScanOptions.defaults());

        assertEquals(java.util.List.of("app.py"), result.files().stream().map(ScannedFile::relativePath).toList());
    }

    @Test
    void identicalContentProducesIdenticalHash(@TempDir Path root) throws IOException {
        Files.writeString(root.resolve("A.java"), "class A {}");
        Files.writeString(root.resolve("B.java"), "class A {}");

        ScanResult result = new RepositoryScanner().scan(root, ScanOptions.defaults());
        var hashes = result.files().stream().map(ScannedFile::contentHash).distinct().toList();
        assertEquals(1, hashes.size(), "same bytes -> same hash");
    }

    @Test
    void followsDirectorySymlinksOnlyWhenRequested(@TempDir Path root) throws IOException {
        Path real = Files.createDirectories(root.resolve("real"));
        Files.writeString(real.resolve("Linked.java"), "class Linked {}");
        Path link = root.resolve("linked");
        try {
            Files.createSymbolicLink(link, real);
        } catch (UnsupportedOperationException | IOException | SecurityException e) {
            Assumptions.assumeTrue(false, "symbolic links are unavailable: " + e.getMessage());
        }

        ScanResult defaultScan = new RepositoryScanner().scan(root, ScanOptions.defaults());
        assertFalse(defaultScan.files().stream().anyMatch(f -> f.relativePath().startsWith("linked/")));

        ScanOptions following = ScanOptions.builder().followSymlinks(true).build();
        ScanResult followedScan = new RepositoryScanner().scan(root, following);
        assertTrue(followedScan.files().stream()
                .anyMatch(f -> f.relativePath().equals("linked/Linked.java")));
    }

    /** Following links must not leave the repository, and must read each link target only once. */
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void followedLinksStayInsideTheRepository(@TempDir Path temp) throws Exception {
        Path root = Files.createDirectories(temp.resolve("repo"));
        Path outside = Files.createDirectories(temp.resolve("outside"));
        Files.writeString(outside.resolve("Private.java"), "class Private {}");
        linkFolder(root.resolve("outside"), outside);
        // Each folder links to every other folder, so the number of possible paths is very high.
        int folders = 9;
        for (int i = 0; i < folders; i++) {
            Files.writeString(Files.createDirectories(root.resolve("d" + i)).resolve("A.java"), "class A {}");
        }
        for (int i = 0; i < folders; i++) {
            for (int k = 0; k < folders; k++) {
                linkFolder(root.resolve("d" + i + "/to" + k), root.resolve("d" + k));
            }
        }
        ScanResult result = new RepositoryScanner().scan(root,
                ScanOptions.builder().followSymlinks(true).build());
        assertFalse(result.files().stream().anyMatch(f -> f.relativePath().contains("Private")));
        assertTrue(result.fileCount() >= folders && result.fileCount() <= 2 * folders, "" + result.fileCount());
    }

    private void linkFolder(Path link, Path target) throws IOException, InterruptedException {
        links.add(link);
        if (System.getProperty("os.name").startsWith("Windows")) {
            // A junction needs no special rights.
            assertEquals(0, new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString())
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor());
        } else {
            Files.createSymbolicLink(link, target);
        }
    }

    @Test
    void rejectsMoreFilesThanTheConfiguredLimit(@TempDir Path root) throws IOException {
        Files.writeString(root.resolve("A.java"), "class A {}");
        Files.writeString(root.resolve("B.java"), "class B {}");

        ScanOptions options = ScanOptions.builder().maxFiles(1).build();
        ScanException error = assertThrows(ScanException.class,
                () -> new RepositoryScanner().scan(root, options));

        assertTrue(error.getMessage().contains("file limit"), error.getMessage());
    }

    @Test
    void rejectsAcceptedContentAboveTheAggregateByteLimit(@TempDir Path root) throws IOException {
        Files.writeString(root.resolve("A.java"), "class A {}");

        ScanOptions options = ScanOptions.builder().maxTotalBytes(5).build();
        ScanException error = assertThrows(ScanException.class,
                () -> new RepositoryScanner().scan(root, options));

        assertTrue(error.getMessage().contains("byte limit"), error.getMessage());
    }

    @Test
    void rejectsNonPositiveResourceLimits() {
        assertThrows(IllegalArgumentException.class,
                () -> ScanOptions.builder().maxFiles(0));
        assertThrows(IllegalArgumentException.class,
                () -> ScanOptions.builder().maxTotalBytes(0));
        assertThrows(IllegalArgumentException.class,
                () -> ScanOptions.builder().maxDurationMillis(0));
        assertThrows(IllegalArgumentException.class,
                () -> ScanOptions.builder().threads(0));
    }

    @Test
    void rejectsAFileThatGrowsAfterDirectoryWalking(@TempDir Path root) throws IOException {
        Path file = root.resolve("Changing.java");
        Files.writeString(file, "class Changing {}");

        ScanException error = assertThrows(ScanException.class,
                () -> RepositoryScanner.sha256(file, 1, Long.MAX_VALUE));

        assertTrue(error.getMessage().contains("changed"), error.getMessage());
    }
}
