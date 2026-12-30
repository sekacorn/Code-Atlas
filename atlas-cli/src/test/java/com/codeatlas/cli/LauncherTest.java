package com.codeatlas.cli;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The start scripts find Java 21 and say what to install when there is none. Windows runs
 * {@code atlas.ps1}, and Linux and macOS run {@code atlas.sh}. The path of the program has a space
 * and brackets, which are wildcards in PowerShell.
 */
class LauncherTest {

    private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    private static final Path THIS_JAVA = Path.of(System.getProperty("java.home"));

    @TempDir
    private Path temp;
    private Path home;
    private Path script;
    private int port = 8137;
    private final Map<String, String> settings = new HashMap<>();

    /** Takes the place of atlas.jar. It writes down the Java version and the arguments. */
    public static final class FakeAtlas {
        public static void main(String[] args) throws Exception {
            Path jar = Path.of(FakeAtlas.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Files.writeString(jar.resolveSibling("called.txt"),
                    Runtime.version().feature() + "\n" + String.join("\n", args));
            System.exit(Integer.parseInt(System.getenv().getOrDefault("FAKE_ATLAS_EXIT", "0")));
        }
    }

    @BeforeEach
    void unpackTheProgram() throws IOException {
        home = Files.createDirectories(temp.resolve("Code [1] & Atlas"));
        String name = WINDOWS ? "atlas.ps1" : "atlas.sh";
        script = Files.copy(Path.of("..", name), home.resolve(name));
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, FakeAtlas.class.getName());
        String file = FakeAtlas.class.getName().replace('.', '/') + ".class";
        try (var jar = new JarOutputStream(Files.newOutputStream(home.resolve("atlas.jar")), manifest);
             var code = FakeAtlas.class.getClassLoader().getResourceAsStream(file)) {
            jar.putNextEntry(new JarEntry(file));
            code.transferTo(jar);
        }
    }

    /** A folder with a "bin" that has a Java which only prints its version. */
    private Path oldJava(String version) throws IOException {
        Path bin = Files.createDirectories(temp.resolve("old java " + version + "/bin"));
        if (WINDOWS) {
            Files.writeString(bin.resolve("java.cmd"), "@echo openjdk version \"" + version + "\" 1>&2\r\n");
        } else {
            Path java = Files.writeString(bin.resolve("java"),
                    "#!/bin/sh\necho 'openjdk version \"" + version + "\"' >&2\n");
            assertTrue(java.toFile().setExecutable(true));
        }
        return bin.getParent();
    }

    private CliRun launch(Path javaHome, Path javaOnPath, String... args) throws Exception {
        List<String> command = new ArrayList<>();
        String system;
        if (WINDOWS) {
            Path root = Path.of(System.getenv("SystemRoot"), "System32");
            command.addAll(List.of(root.resolve("WindowsPowerShell/v1.0/powershell.exe").toString(),
                    "-NoProfile", "-ExecutionPolicy", "Bypass", "-File"));
            system = root.toString();
        } else {
            command.add("/bin/bash");
            Path tools = temp.resolve("tools");
            if (!Files.exists(tools)) {
                // Only the tools that the script needs, because /usr/bin can have a Java.
                Files.createDirectories(tools);
                for (String tool : List.of("bash", "sh", "dirname", "mkdir", "sed", "head", "cat", "sleep", "rm", "ps")) {
                    Path real = Files.exists(Path.of("/bin", tool)) ? Path.of("/bin", tool) : Path.of("/usr/bin", tool);
                    Files.createSymbolicLink(tools.resolve(tool), real);
                }
            }
            system = tools.toString();
        }
        command.add(script.toString());
        command.addAll(List.of(args));
        Path output = temp.resolve("output.txt");
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile());
        builder.environment().keySet().removeIf(k -> k.equalsIgnoreCase("PATH") || k.equals("JAVA_HOME")
                || k.equals("JAVA_TOOL_OPTIONS") || k.equals("ATLAS_HARDENED"));
        builder.environment().putAll(settings);
        builder.environment().put("PATH", javaOnPath == null ? system
                : javaOnPath.resolve("bin") + System.getProperty("path.separator") + system);
        builder.environment().put("ATLAS_PORT", "" + port);
        builder.environment().put("ATLAS_NO_BROWSER", "1");
        if (javaHome != null) {
            builder.environment().put("JAVA_HOME", javaHome.toString());
        }
        Process process = builder.start();
        process.getOutputStream().close();
        assertTrue(process.waitFor(2, TimeUnit.MINUTES), "the script did not end");
        return new CliRun(process.exitValue(), new String(Files.readAllBytes(output), StandardCharsets.UTF_8));
    }

    private List<String> called() throws IOException {
        return Files.readAllLines(home.resolve("called.txt"));
    }

    private void assertSaysWhatToInstall(CliRun run, String found) {
        assertEquals(1, run.exit(), run.output());
        assertTrue(run.output().contains("Code Atlas needs Java 21 or newer."), run.output());
        assertTrue(run.output().contains(found), run.output());
        assertTrue(run.output().contains("Install a JDK, version 21 or newer."), run.output());
        assertTrue(run.output().contains("set JAVA_HOME to its folder"), run.output());
        assertFalse(run.output().contains("Exception") || run.output().contains("UnsupportedClassVersionError"),
                run.output());
        assertFalse(Files.exists(home.resolve("called.txt")), "the program must not start");
    }

    @Test
    void javaHomeComesBeforeAnOlderJavaOnThePath() throws Exception {
        CliRun run = launch(THIS_JAVA, oldJava("11.0.32"), "--version");
        assertEquals(0, run.exit(), run.output());
        assertEquals(List.of("" + Runtime.version().feature(), "--version"), called());
    }

    @Test
    void anOlderJavaHomeDoesNotHideAGoodJavaOnThePath() throws Exception {
        CliRun run = launch(oldJava("11.0.32"), THIS_JAVA, "--version");
        assertEquals(0, run.exit(), run.output());
        assertEquals("" + Runtime.version().feature(), called().get(0));
    }

    @Test
    void anOlderJavaGetsAPlainMessage() throws Exception {
        for (String[] java : new String[][] {{"11.0.32", "11"}, {"1.8.0_402", "8"}, {"20.0.2", "20"}}) {
            assertSaysWhatToInstall(launch(null, oldJava(java[0]), "scan", home.toString()),
                    "Found Java " + java[1] + " from PATH");
            assertSaysWhatToInstall(launch(oldJava(java[0]), null, "explore"),
                    "Found Java " + java[1] + " from JAVA_HOME");
        }
    }

    @Test
    void noJavaGetsAPlainMessage() throws Exception {
        assertSaysWhatToInstall(launch(null, null, "scan", home.toString()), "This computer has no Java");
        assertSaysWhatToInstall(launch(temp.resolve("missing"), null, "scan", home.toString()),
                "there is no Java in it");
    }

    @Test
    void pathsWithASpaceReachTheProgram() throws Exception {
        Path repo = Files.createDirectories(temp.resolve("my repository")).toRealPath();
        CliRun run = launch(THIS_JAVA, null, "scan", repo.toString());
        assertEquals(0, run.exit(), run.output());
        assertEquals("scan", called().get(1));
        assertTrue(Files.isSameFile(repo, Path.of(called().get(2))), called().toString());
        assertEquals("--out", called().get(3));
        assertEquals("atlas-report", Path.of(called().get(4)).getFileName().toString());

        // The explorer starts in the background. The fake program ends at once, so no browser opens.
        Files.delete(home.resolve("called.txt"));
        launch(THIS_JAVA, null, "explore");
        for (int i = 0; i < 300 && (!Files.exists(home.resolve("called.txt")) || called().size() < 6); i++) {
            Thread.sleep(100);
        }
        assertEquals(List.of("serve", "--repo"), called().subList(1, 3));
        assertTrue(Files.isSameFile(repo, Path.of(called().get(3))), called().toString());

        CliRun hardened = launch(THIS_JAVA, null, "--hardened", "scan", repo.toString(), "--out", "a b");
        assertEquals(0, hardened.exit(), hardened.output());
        assertEquals(List.of("--hardened", "scan", repo.toString(), "--out", "a b"), called().subList(1, 6));
    }

    @Test
    void aPathWithoutQuotesIsNotCutOff() throws Exception {
        CliRun run = launch(THIS_JAVA, null, "scan", "C:/my", "repository");
        assertEquals(2, run.exit(), run.output());
        assertTrue(run.output().contains("Put quotes around a path"), run.output());
    }

    /** Linux and macOS cannot run a script with Windows line ends or without the right to run. */
    @Test
    void theShellScriptCanRunOnLinuxAndMacOs() throws IOException {
        assertTrue(WINDOWS || Files.isExecutable(Path.of("..", "atlas.sh")), "atlas.sh has no right to run");
        assertTrue(Files.readString(Path.of("..", ".gitattributes")).contains("*.sh text eol=lf"));
        assertFalse(Files.readString(Path.of("..", "atlas.sh")).contains("\r"));
    }

    /** A process id can belong to another program later, for example after a restart of the computer. */
    @Test
    void stopLeavesAnotherProgramRunning() throws Exception {
        Path state = Files.createDirectories(home.resolve(".atlas-run"));
        Process other = new ProcessBuilder(WINDOWS ? List.of("ping", "-n", "300", "127.0.0.1") : List.of("sleep", "300"))
                .redirectErrorStream(true).redirectOutput(temp.resolve("other.txt").toFile()).start();
        try {
            for (String content : List.of("" + other.pid(), other.pid() + " 12345", other.pid() + "\n")) {
                for (String[] stop : new String[][] {{"server.pid", "stop"}, {"explorer.pid", "explore-stop"}}) {
                    Files.writeString(state.resolve(stop[0]), content);
                    CliRun run = launch(THIS_JAVA, null, stop[1]);
                    assertTrue(other.isAlive(), run.output());
                    assertTrue(run.output().contains("Process " + other.pid()
                            + " is not the one that Code Atlas started, so it was not stopped."), run.output());
                    assertFalse(Files.exists(state.resolve(stop[0])), "the old number is of no more use");
                }
            }
            Files.writeString(state.resolve("server.pid"), "" + other.pid());
            CliRun status = launch(THIS_JAVA, null, "status");
            assertTrue(status.output().contains("report server: stopped"), status.output());
            assertTrue(status.output().contains("jar: "), status.output());
        } finally {
            other.destroyForcibly().waitFor();
        }
    }

    @Test
    void stopEndsTheServerThatTheScriptStarted() throws Exception {
        Files.writeString(Files.createDirectories(home.resolve("atlas-report")).resolve("report.html"), "<p>report</p>");
        try (ServerSocket free = new ServerSocket(0)) {
            port = free.getLocalPort();
        }
        CliRun start = launch(THIS_JAVA, null, "start");
        assertEquals(0, start.exit(), start.output());
        long pid = Long.parseLong(Files.readString(home.resolve(".atlas-run/server.pid")).trim().split(" ")[0]);
        CliRun status = launch(THIS_JAVA, null, "status");
        assertTrue(status.output().contains("(running)"), status.output());
        CliRun stop = launch(THIS_JAVA, null, "stop");
        assertTrue(stop.output().contains("Report server stopped."), stop.output());
        for (int i = 0; i < 100 && ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false); i++) {
            Thread.sleep(100);
        }
        assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
    }

    @Test
    void theOtherCommandsWorkInAFolderWithBrackets() throws Exception {
        Path repo = Files.createDirectories(temp.resolve("my [2] repository"));
        assertEquals(0, launch(THIS_JAVA, null, "scan", repo.toString()).exit());
        for (String command : List.of("onboard", "orient")) {
            CliRun run = launch(THIS_JAVA, null, command);
            assertEquals(0, run.exit(), run.output());
            assertEquals(command, called().get(1));
        }
    }

    @Test
    void hardenedModeStartsNoServer() throws Exception {
        Files.writeString(Files.createDirectories(home.resolve("atlas-report")).resolve("report.html"), "<p>report</p>");
        Files.writeString(Files.createDirectories(home.resolve(".atlas-run")).resolve("last-repo"), temp.toString());
        for (String value : List.of("1", "true", "TRUE")) {
            settings.put("ATLAS_HARDENED", value);
            for (String command : List.of("start", "explore")) {
                CliRun run = launch(THIS_JAVA, null, command);
                assertEquals(1, run.exit(), run.output());
                assertTrue(run.output().contains("hardened mode"), run.output());
                assertFalse(Files.exists(home.resolve(".atlas-run/server.pid")), run.output());
                assertFalse(Files.exists(home.resolve("called.txt")), run.output());
            }
        }
    }

    @Test
    void aFailedCommandGivesItsExitCode() throws Exception {
        Files.writeString(Files.createDirectories(home.resolve(".atlas-run")).resolve("last-repo"), temp.toString());
        settings.put("FAKE_ATLAS_EXIT", "4");
        assertEquals(4, launch(THIS_JAVA, null, "orient").exit());
        assertEquals(4, launch(THIS_JAVA, null, "lineage", "foo").exit());
        for (String[] command : new String[][] {{"graph", "call"}, {"onboard"}, {"scan", oldJava("11").toString()}}) {
            assertEquals(1, launch(THIS_JAVA, null, command).exit(), command[0]);
        }
        settings.clear();
        assertEquals(0, launch(THIS_JAVA, null, "orient").exit());
    }

    /** The scripts write into the folder of Code Atlas, so this folder must not be in the repository. */
    @Test
    void aRepositoryThatContainsCodeAtlasIsRefused() throws Exception {
        for (Path repo : List.of(temp, home)) {
            // The temporary folder can have a short Windows name. atlas.jar refuses that one itself.
            CliRun run = launch(THIS_JAVA, null, "scan", repo.toRealPath().toString());
            assertEquals(1, run.exit(), run.output());
            assertTrue(run.output().contains("Move the folder of Code Atlas"), run.output());
            assertFalse(Files.exists(home.resolve("called.txt")), run.output());
        }
    }
}
