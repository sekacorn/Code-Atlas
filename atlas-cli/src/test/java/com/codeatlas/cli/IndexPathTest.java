package com.codeatlas.cli;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Each command takes the value of "--index" as a path only. */
class IndexPathTest {

    @TempDir
    Path temp;

    private Path repo;

    @BeforeEach
    void repository() throws IOException {
        repo = Files.createDirectories(temp.resolve("repo"));
        Files.writeString(repo.resolve("A.java"), "public class A { }\n");
    }

    @ParameterizedTest
    @ValueSource(strings = {"scan REPO -o OUT", "onboard REPO --output OUT", "onboard REPO --output OUT --full-rebuild",
            "orient", "graph --type calls", "serve --port 0", "lineage A", "summarize A", "investigate A",
            "tool get_repository_summary"})
    void aPathWithDatabaseOptionsIsRefused(String command) throws IOException {
        List<Object> args = new ArrayList<>();
        for (String word : command.split(" ")) {
            args.add(word.replace("REPO", repo.toString()).replace("OUT", temp.resolve("out").toString()));
        }
        args.addAll(List.of("--index", temp.resolve("index;MODE=MySQL/atlas")));
        CliRun run = CliRun.atlas(args.toArray());
        assertNotEquals(0, run.exit(), run.output());
        assertTrue(run.output().contains("semicolon"), run.output());
        assertFalse(run.output().contains("\tat "), run.output());
        try (var files = Files.list(temp)) {
            assertEquals(List.of(repo), files.toList());
        }
    }

    @Test
    void aPathWithSpacesWorks() {
        Path index = temp.resolve("my index/code atlas");
        CliRun scan = CliRun.atlas("scan", repo, "-o", temp.resolve("my report"), "--index", index);
        assertEquals(0, scan.exit(), scan.output());
        CliRun orient = CliRun.atlas("orient", "--index", index);
        assertEquals(0, orient.exit(), orient.output());
    }
}
