package com.codeatlas.cli;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** No command writes into the repository that it reads, or through a link that it finds there. */
class OutputPlacesTest {

    @TempDir
    Path temp;

    private Path repo;
    private Path index;
    private final List<Path> links = new ArrayList<>();

    @BeforeEach
    void repository() throws IOException {
        repo = Files.createDirectories(temp.resolve("repo"));
        Files.writeString(repo.resolve("A.java"), "public class A { }\n");
        Files.createDirectories(repo.resolve("sub"));
        index = temp.resolve("index/atlas");
    }

    /** JUnit would walk through the links when it deletes the temporary folder. */
    @AfterEach
    void deleteLinks() throws IOException {
        for (Path link : links) {
            Files.deleteIfExists(link);
        }
    }

    private Path linkTo(Path target, String name) throws Exception {
        Path link = temp.resolve(name);
        links.add(link);
        LinksTest.linkToFolder(link, target);
        return link;
    }

    /** All paths in the repository with their content. */
    private Map<String, String> content() throws IOException {
        Map<String, String> all = new TreeMap<>();
        try (var files = Files.walk(repo)) {
            for (Path p : files.toList()) {
                all.put(repo.relativize(p).toString(), Files.isDirectory(p) ? "" : new String(Files.readAllBytes(p), StandardCharsets.ISO_8859_1));
            }
        }
        return all;
    }

    private void assertRefused(Object... command) throws IOException {
        Map<String, String> before = content();
        CliRun run = CliRun.atlas(command);
        assertEquals(2, run.exit(), List.of(command) + run.output());
        assertTrue(run.output().contains("inside the repository"), run.output());
        assertFalse(run.output().contains("\tat "), run.output());
        assertEquals(before, content(), "the repository must stay as it is");
    }

    @Test
    void aPlaceInsideTheRepositoryIsRefused() throws Exception {
        assertEquals(0, CliRun.atlas("scan", repo, "--index", index, "-o", temp.resolve("report")).exit());
        Path alias = linkTo(repo, "alias");
        Path intoRepo = linkTo(repo.resolve("sub"), "into");
        Files.writeString(repo.resolve("sub/atlas.mv.db"), "a file of the user");
        for (Path[] names : new Path[][] {{repo, repo}, {repo, repo.resolve("new/deep")}, {alias, repo.resolve("sub")},
                {repo, alias.resolve("x")}, {repo, intoRepo}, {repo, intoRepo.resolve("x")},
                {repo, temp.resolve("other/../repo/x")}}) {
            Path from = names[0];
            Path to = names[1];
            assertRefused("scan", from, "--index", index, "-o", to);
            assertRefused("scan", from, "--in-memory", "-o", to);
            assertRefused("scan", from, "--index", to.resolve("atlas"), "-o", temp.resolve("report"));
            assertRefused("onboard", from, "--index", index, "--output", to);
            assertRefused("onboard", from, "--index", to.resolve("atlas"), "--output", temp.resolve("report"));
            assertRefused("onboard", from, "--full-rebuild", "--index", to.resolve("atlas"), "--output", temp.resolve("report"));
            assertRefused("graph", "--type", "call", "--index", index, "-o", to.resolve("graph.svg"));
        }
    }

    @Test
    void aFolderWithASimilarNameIsOutside() {
        CliRun run = CliRun.atlas("scan", repo, "--index", temp.resolve("repo-index/atlas"), "-o", temp.resolve("repo-report"));
        assertEquals(0, run.exit(), run.output());
        assertTrue(Files.exists(temp.resolve("repo-report/report.html")));
    }

    /** A second name of a file is a link too, and it needs no special rights on Windows. */
    @Test
    void aLinkInTheOutputFolderIsReplacedAndNotFollowed() throws Exception {
        List<String> names = List.of("report.html", "report.json", "dead-code.csv", "complexity.csv",
                "onboarding-report.json", "onboarding-report.html", "onboarding-report.txt", "graph.svg");
        Path target = Files.writeString(temp.resolve("private.txt"), "PRESERVE");
        for (boolean symbolic : new boolean[] {false, true}) {
            Path out = Files.createDirectories(temp.resolve("out " + symbolic));
            for (String name : names) {
                if (!symbolic) {
                    Files.createLink(out.resolve(name), target);
                } else {
                    try {
                        Files.createSymbolicLink(out.resolve(name), target);
                    } catch (IOException e) {
                        Assumptions.abort("this account cannot create symbolic links");
                    }
                }
            }
            CliRun scan = CliRun.atlas("scan", repo, "--index", index, "-o", out);
            assertEquals(0, scan.exit(), scan.output());
            CliRun onboard = CliRun.atlas("onboard", repo, "--index", index, "--output", out);
            assertEquals(0, onboard.exit(), onboard.output());
            CliRun graph = CliRun.atlas("graph", "--type", "call", "--index", index, "-o", out.resolve("graph.svg"));
            assertEquals(0, graph.exit(), graph.output());
            assertEquals("PRESERVE", Files.readString(target));
            for (String name : names) {
                assertFalse(Files.isSymbolicLink(out.resolve(name)), name);
                assertFalse(Files.readString(out.resolve(name)).contains("PRESERVE"), name);
            }
            try (var files = Files.list(out)) {
                assertEquals(names.size(), files.count(), "no temporary file stays");
            }
        }
    }

    @Test
    void anIndexFileThatIsALinkIsRefused() throws Exception {
        Path target = Files.writeString(temp.resolve("private.txt"), "PRESERVE");
        Files.createDirectories(index.getParent());
        try {
            Files.createSymbolicLink(Path.of(index + ".mv.db"), target);
        } catch (IOException e) {
            Assumptions.abort("this account cannot create symbolic links");
        }
        CliRun run = CliRun.atlas("scan", repo, "--index", index, "-o", temp.resolve("report"));
        assertEquals(2, run.exit(), run.output());
        assertEquals("PRESERVE", Files.readString(target));
    }

    /** Runs the program in a folder, with a home folder of its own. */
    private CliRun atlasIn(Path folder, Path home, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Duser.home=" + home, "-cp", System.getProperty("java.class.path"), AtlasCli.class.getName()));
        command.addAll(List.of(args));
        Path log = temp.resolve("log.txt");
        Process process = new ProcessBuilder(command).directory(folder.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile()).start();
        assertTrue(process.waitFor(90, TimeUnit.SECONDS), "the program did not end");
        return new CliRun(process.exitValue(), new String(Files.readAllBytes(log), StandardCharsets.UTF_8));
    }

    @Test
    void theDefaultPlaceMovesOutOfTheRepository() throws Exception {
        Path home = Files.createDirectories(temp.resolve("home"));
        Path outside = Files.createDirectories(temp.resolve("outside"));
        Files.writeString(outside.resolve("report.html"), "PRESERVE");
        for (boolean linked : new boolean[] {false, true}) {
            Path planted = repo.resolve("atlas-report");
            if (linked) {
                Files.delete(planted.resolve("report.html"));
                Files.delete(planted);
                links.add(planted);
                LinksTest.linkToFolder(planted, outside);
            } else {
                Files.createLink(Files.createDirectories(planted).resolve("report.html"), outside.resolve("report.html"));
            }
            Map<String, String> before = linked ? Map.of() : content();
            for (String command : List.of("scan", "onboard")) {
                CliRun run = atlasIn(repo, home, "--hardened", command, ".");
                assertEquals(0, run.exit(), run.output());
                assertTrue(run.output().contains("would be inside the repository"), run.output());
            }
            assertEquals("PRESERVE", Files.readString(outside.resolve("report.html")));
            assertEquals(1, outside.toFile().list().length);
            if (!linked) {
                assertEquals(before, content());
            }
        }
        for (String[] place : new String[][] {{"reports", "report.html"}, {"onboarding", "onboarding-report.html"}}) {
            Path folder = home.resolve(".code-atlas").resolve(place[0]);
            try (var folders = Files.list(folder)) {
                assertTrue(Files.exists(folders.findFirst().orElseThrow().resolve(place[1])));
            }
        }
    }

    @Test
    void theHomeFolderCannotBeScannedWithTheDefaultIndexInIt() throws Exception {
        Map<String, String> before = content();
        CliRun run = atlasIn(temp, repo, "scan", "repo");
        assertEquals(2, run.exit(), run.output());
        assertTrue(run.output().contains("--index"), run.output());
        assertEquals(before, content());
    }

    @Test
    void theScanOfAnotherRepositoryIsNotShownUnderAWrongName() throws Exception {
        Path other = Files.createDirectories(temp.resolve("other"));
        Files.writeString(other.resolve("Beta.java"), "public class Beta { public static void main(String[] a) { } }\n");
        assertEquals(0, CliRun.atlas("scan", other, "--index", index, "-o", temp.resolve("report")).exit());
        for (Object[] command : new Object[][] {{"onboard", repo, "--output", temp.resolve("guide"), "--index", index},
                {"serve", "--port", "0", "--repo", repo, "--index", index}}) {
            CliRun run = CliRun.atlas(command);
            assertEquals(4, run.exit(), run.output());
            assertTrue(run.output().contains("other") && run.output().contains("another repository"), run.output());
        }
        assertFalse(Files.exists(temp.resolve("guide")));

        // Another name of the same folder is no other repository.
        CliRun alias = CliRun.atlas("onboard", linkTo(other, "alias"), "--output", temp.resolve("guide"), "--index", index);
        assertEquals(0, alias.exit(), alias.output());
        assertTrue(alias.output().contains("Reusing"), alias.output());

        CliRun again = CliRun.atlas("onboard", repo, "--scan", "--output", temp.resolve("guide"), "--index", index);
        assertEquals(0, again.exit(), again.output());
        assertFalse(Files.readString(temp.resolve("guide/onboarding-report.json")).contains("Beta"));
    }
}
