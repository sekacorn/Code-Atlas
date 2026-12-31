package com.codeatlas.cli;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A saved scan of an older version is never used without a word. */
class OldScansTest {

    private static final String REUSED = "Reusing the latest completed scan";
    private static final String OUTDATED = "made by an older or different version of Code Atlas";
    /** An older version writes no notes, and leaves the notes of an earlier scan as they are. */
    private static final String NO_NOTES = "UPDATE meta SET v = '0' WHERE k = 'notes_of_scan'";

    @TempDir
    Path temp;
    private Path repo;
    private Path index;

    /** One file for each parser. The Python file counts only in the build that has the Python parser. */
    @BeforeEach
    void scan() throws IOException {
        repo = Files.createDirectories(temp.resolve("my repo"));
        index = temp.resolve("my index/atlas");
        for (var file : Map.of("App.java", "class App { void run() { } }\n",
                "ops.adb", "procedure Ops is\nbegin\n   null;\nend Ops;\n",
                "orders.sql", "CREATE TABLE orders (id INT);\n",
                "app.properties", "a.b=1\n",
                "pom.xml", "<project><groupId>g</groupId><artifactId>a</artifactId><version>1</version></project>\n",
                "pyproject.toml", "[project]\nname = \"a\"\n",
                "app.py", "def run():\n    pass\n",
                "notes.xyz", "no parser reads this\n").entrySet()) {
            Files.writeString(repo.resolve(file.getKey()), file.getValue());
        }
        assertEquals(0, onboard().exit());
    }

    private CliRun onboard() {
        return CliRun.atlas("onboard", repo, "--index", index, "--output", temp.resolve("report"));
    }

    private void sql(String statement) throws SQLException {
        try (var db = DriverManager.getConnection("jdbc:h2:file:" + index); var st = db.createStatement()) {
            assertEquals(1, st.executeUpdate(statement), statement);
        }
    }

    private Map<String, String> parsers() throws SQLException {
        Map<String, String> parsers = new TreeMap<>();
        try (var db = DriverManager.getConnection("jdbc:h2:file:" + index); var st = db.createStatement();
             var rows = st.executeQuery("SELECT path, parser_version FROM cache_file WHERE parser_id IS NOT NULL")) {
            while (rows.next()) {
                parsers.put(rows.getString(1), rows.getString(2));
            }
        }
        return parsers;
    }

    private void assertScannedAgainOnce(String reason) {
        CliRun again = onboard();
        assertEquals(0, again.exit(), again.output());
        assertTrue(again.output().contains(OUTDATED) && !again.output().contains(REUSED), reason + again.output());
        CliRun after = onboard();
        assertTrue(after.output().contains(REUSED) && !after.output().contains(OUTDATED), reason + after.output());
    }

    @Test
    void onboardScansAgainWhenTheParserOfAnyLanguageHasChanged() throws SQLException {
        Map<String, String> parsers = parsers();
        assertTrue(parsers.size() >= 6, parsers.toString());
        for (String file : parsers.keySet()) {
            sql("UPDATE cache_file SET parser_version = 'old' WHERE path = '" + file + "'");
            assertScannedAgainOnce(file);
            assertEquals(parsers, parsers(), file);
        }
    }

    @Test
    void onboardScansAgainWhenAnOlderVersionMadeTheScan() throws SQLException {
        sql(NO_NOTES);
        assertScannedAgainOnce("no notes");
        sql("UPDATE meta SET v = 'old' WHERE k = 'scan.shared_version'");
        assertScannedAgainOnce("shared code");
    }

    @Test
    void onboardScansAgainWhenANewParserReadsTheFile() throws SQLException {
        sql("UPDATE cache_file SET parser_id = NULL, parser_version = NULL, parse_status = 'SKIPPED'"
                + " WHERE path = 'App.java'");
        assertScannedAgainOnce("new parser");
    }

    @Test
    void serveNamesTheCommandToRunAndTheCommandWorks() throws SQLException, IOException {
        sql(NO_NOTES);
        for (List<String> option : List.of(List.of("--repo", repo.toString()), List.<String>of())) {
            CliRun serve = CliRun.atlas(java.util.stream.Stream.concat(
                    java.util.stream.Stream.of("serve", "--port", "0", "--index", index.toString()),
                    option.stream()).toArray());
            assertEquals(4, serve.exit(), serve.output());
            assertTrue(serve.output().contains(OUTDATED), serve.output());
            assertTrue(serve.output().contains("  atlas scan \"" + repo.toAbsolutePath() + "\" --index \""
                    + index.toAbsolutePath() + "\""), serve.output());
        }
        CliRun scan = CliRun.atlas("scan", repo.toAbsolutePath(), "--index", index.toAbsolutePath(),
                "--out", temp.resolve("scan report"));
        assertEquals(0, scan.exit(), scan.output());
        assertTrue(onboard().output().contains(REUSED));
    }

    @Test
    void serveDoesNotGuessTheFolderOfARelativePath() throws SQLException {
        sql(NO_NOTES);
        sql("UPDATE scan SET root = '.'");
        CliRun serve = CliRun.atlas("serve", "--port", "0", "--index", index);
        assertTrue(serve.output().contains("scan \"<folder of the repository>\" --index"), serve.output());
    }

    /** Nobody knows what the path was relative to, and the old scan is replaced in any case. */
    @Test
    void onboardScansAgainWhenAnOlderVersionSavedARelativePath() throws SQLException {
        sql(NO_NOTES);
        sql("UPDATE scan SET root = '.'");
        CliRun run = onboard();
        assertEquals(0, run.exit(), run.output());
        assertTrue(run.output().contains("scanned again"), run.output());
    }

    @Test
    void theOtherCommandsWarnAndGoOn() throws SQLException {
        for (boolean old : List.of(false, true)) {
            if (old) {
                sql(NO_NOTES);
            }
            for (List<String> command : List.of(List.of("orient"), List.of("graph", "--type", "dependency"),
                    List.of("lineage", "sql:table:orders"), List.of("summarize", "java:method:App#run()"),
                    List.of("investigate", "sql:table:orders"), List.of("tool", "get_repository_summary"))) {
                CliRun run = CliRun.atlas(java.util.stream.Stream.concat(command.stream(),
                        java.util.stream.Stream.of("--repo", repo.toString(), "--index", index.toString())).toArray());
                assertEquals(0, run.exit(), command + run.output());
                assertEquals(old, run.output().contains("Warning: The saved scan was " + OUTDATED), command + run.output());
                assertFalse(run.output().lines().count() < 2, command + run.output());
            }
        }
    }
}
