package com.codeatlas.cli;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Text from a repository cannot send commands to a terminal or change how a report reads. */
class SafeOutputTest {

    private static final String NORMAL = "\u00fcber-\u65e5\u672c-\u0645\u0631\u062d\u0628\u0627-\ud83d\ude80";

    @TempDir
    Path temp;

    private Path repo;
    private Path index;

    @BeforeEach
    void repositoryWithControlCharactersInARoute() throws IOException {
        repo = Files.createDirectories(temp.resolve("repo"));
        index = temp.resolve("index/atlas");
        String route = "/" + NORMAL + "/x\u001b[31m\u0085\u009b2J\u007f\u202e\u2066\u200f\u061c\u2028Forged: line";
        Files.writeString(repo.resolve("Api.java"), """
                package a;
                @RestController
                public class Api {
                    @GetMapping("%s")
                    public String get(@RequestParam String q) {
                        if (q.isEmpty()) { return ""; }
                        return q;
                    }
                }
                """.formatted(route), StandardCharsets.UTF_8);
        scan();
    }

    private void scan() {
        CliRun scan = CliRun.atlas("scan", repo, "--index", index, "-o", temp.resolve("report"));
        assertEquals(0, scan.exit(), scan.output());
        assertClean(scan.output());
    }

    private static void assertClean(String text) {
        text.codePoints().filter(c -> c != '\n' && c != '\r' && c != '\t')
                .filter(c -> Character.getType(c) == Character.CONTROL || Character.getType(c) == Character.SURROGATE
                        || c == 0x61c || c == 0x200e || c == 0x200f || c >= 0x2028 && c <= 0x202e
                        || c >= 0x2066 && c <= 0x2069)
                .findFirst().ifPresent(c -> {
                    throw new AssertionError("character " + Integer.toHexString(c) + " in " + text);
                });
        assertFalse(text.lines().anyMatch(l -> l.startsWith("Forged")), text);
    }

    @Test
    void theFilesOfScanAndOnboardAreClean() throws IOException {
        CliRun run = CliRun.atlas("onboard", repo, "--index", index, "--output", temp.resolve("onboarding"));
        assertEquals(0, run.exit(), run.output());
        for (String folder : List.of("report", "onboarding")) {
            int withRoute = 0;
            try (var files = Files.list(temp.resolve(folder))) {
                for (Path file : files.toList()) {
                    String text = Files.readString(file);
                    assertClean(text);
                    withRoute += text.contains(NORMAL) ? 1 : 0;
                }
            }
            assertTrue(withRoute >= 2, folder + " must still show the normal part of the route");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"orient", "orient --format json", "onboard REPO --output OUT", "onboard REPO --output OUT --format json",
            "tool search_entities --query /", "graph --type architecture --format dot", "graph --type architecture --format svg",
            "graph --type calls --format dot", "summarize ID", "summarize ID --format json", "investigate ID",
            "investigate ID --format json", "lineage ID", "lineage ID --format json", "lineage /x"})
    void theConsoleIsClean(String command) throws Exception {
        String id = CliRun.atlas("tool", "search_entities", "--query", "/", "--index", index).output();
        id = id.substring(id.indexOf("java:endpoint:"));
        id = id.substring(0, id.indexOf('"'));
        List<Object> args = new ArrayList<>();
        for (String word : command.split(" ")) {
            args.add(word.equals("REPO") ? repo : word.equals("OUT") ? temp.resolve("out")
                    : word.equals("ID") ? unescape(id) : word);
        }
        args.addAll(List.of("--index", index));
        CliRun run = CliRun.atlas(args.toArray());
        assertClean(run.output());
    }

    /** Reads the escapes of a JSON text, as a program that calls the tool does. */
    private static String unescape(String json) {
        return Pattern.compile("\\\\(?:u([0-9a-f]{4})|(.))").matcher(json).replaceAll(m -> Matcher.quoteReplacement(
                m.group(1) == null ? m.group(2) : String.valueOf((char) Integer.parseInt(m.group(1), 16))));
    }

    @Test
    void theProgramPrintsCleanTextAndKeepsNormalText() throws Exception {
        String output = program("orient", "--index", index.toString());
        assertClean(output);
        assertTrue(output.contains(NORMAL), output);
    }

    @Test
    void theProgramCleansTheMessageForAWrongArgument() throws Exception {
        String output = program("scan", "a", "x\u001b[2Jy");
        assertClean(output);
        assertTrue(output.contains("Unmatched argument at index 2") && output.contains("[2Jy"), output);
    }

    private static String program(String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-Dpicocli.ansi=false", "-cp", System.getProperty("java.class.path"),
                "com.codeatlas.cli.AtlasCli"));
        command.addAll(List.of(args));
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(p.waitFor(60, TimeUnit.SECONDS));
        return output;
    }
}
