package com.codeatlas.core;

import com.codeatlas.index.AtlasStore;
import com.codeatlas.model.Entity;
import com.codeatlas.model.SoftwareModel;
import com.codeatlas.parser.api.ParseIssue;
import com.codeatlas.parser.api.ParseRequest;
import com.codeatlas.parser.api.ParseResult;
import com.codeatlas.parser.api.RepositoryParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end proof of the persistent-scan architecture: conservative reuse of
 * unchanged parser results, correct reaction to changed and deleted files,
 * persistence across restart, and failed-scan protection.
 */
class IncrementalReuseTest {

    private static void writeFixture(Path repo) throws IOException {
        Files.createDirectories(repo.resolve("src"));
        Files.writeString(repo.resolve("src/Service.java"), """
                package com.x;
                public class Service {
                    public void run() { helper(); }
                    private void helper() { }
                }
                """);
        Files.writeString(repo.resolve("src/Util.java"), """
                package com.x;
                public class Util {
                    public static int twice(int v) { return v * 2; }
                }
                """);
    }

    private static PipelineConfig configWith(Path index) {
        return PipelineConfig.builder().indexPath(index).build();
    }

    @Test
    void secondScanReusesAllUnchangedFilesAndStaysIdentical(@TempDir Path repo, @TempDir Path indexDir)
            throws IOException {
        writeFixture(repo);
        Path index = indexDir.resolve("atlas");
        CodeAtlasPipeline pipeline = CodeAtlasPipeline.withDiscoveredParsers();

        PipelineResult first = pipeline.run(repo, configWith(index));
        assertEquals(0, first.coverage().filesReused(), "first scan has nothing to reuse");
        assertEquals(2, first.coverage().filesAnalyzed());

        PipelineResult second = pipeline.run(repo, configWith(index));
        assertEquals(2, second.coverage().filesReused(), "unchanged files must be reused");
        assertEquals(2, second.coverage().filesAnalyzed(), "reused files still count as analyzed");
        assertEquals(first.scanId(), second.scanId(), "identical content -> identical scan id");
        assertEquals(ids(first.model()), ids(second.model()),
                "reused facts must be indistinguishable from re-parsing");
        assertEquals(2, second.changes().unchanged().size());
    }

    /** Several files declare parts of one entity, so the order in which they are merged has an effect. */
    @Test
    void aScanThatReusesSomeFilesSavesTheSameFactsAsANewScan(@TempDir Path repo, @TempDir Path indexDir)
            throws IOException {
        for (String unit : List.of("a", "b", "c")) {
            Files.writeString(repo.resolve(unit + ".ads"),
                    "package " + unit + " is\n   procedure Run (X : Integer);\nend " + unit + ";\n");
            Files.writeString(repo.resolve(unit + ".adb"), "package body " + unit + " is\n"
                    + "   procedure Run (X : Integer) is\n   begin\n      null;\n   end Run;\nend " + unit + ";\n");
        }
        for (String folder : List.of("t1", "t2", "t3")) { // three programs with the same names
            Files.createDirectories(repo.resolve(folder));
            Files.writeString(repo.resolve(folder + "/test.adb"), "-- " + folder + "\n".repeat(folder.charAt(1) - '0')
                    + "procedure Test is\n   package Arg is\n      procedure Go;\n   end Arg;\n"
                    + "begin\n   null;\nend Test;\n");
        }
        CodeAtlasPipeline pipeline = CodeAtlasPipeline.withDiscoveredParsers();
        pipeline.run(repo, configWith(indexDir.resolve("reused")));
        for (String changed : List.of("a.adb", "b.ads", "t1/test.adb")) {
            Files.writeString(repo.resolve(changed), "\n" + Files.readString(repo.resolve(changed)));
        }
        PipelineResult reused = pipeline.run(repo, configWith(indexDir.resolve("reused")));
        assertEquals(6, reused.coverage().filesReused());
        pipeline.run(repo, configWith(indexDir.resolve("new")));
        assertEquals(savedFacts(indexDir.resolve("new")), savedFacts(indexDir.resolve("reused")));
    }

    /** Everything that a saved scan has, in the saved order of the relationships and diagnostics. */
    private static List<String> savedFacts(Path index) {
        try (AtlasStore store = AtlasStore.atPathReadOnly(index)) {
            SoftwareModel model = store.loadModel();
            List<String> facts = new java.util.ArrayList<>(model.entities().stream()
                    .map(e -> e.id() + " " + e.location() + " " + new java.util.TreeMap<>(e.attributes())).sorted().toList());
            model.relationships().forEach(r -> facts.add(r.kind() + " " + r.fromId() + " " + r.toId() + " "
                    + r.location() + " " + r.status() + " " + new java.util.TreeMap<>(r.attributes())));
            store.loadDiagnostics().forEach(d -> facts.add(d.code() + " " + d.message()));
            return facts;
        }
    }

    @Test
    void changedFileIsReparsedAndItsFactsReplaced(@TempDir Path repo, @TempDir Path indexDir) throws IOException {
        writeFixture(repo);
        Path index = indexDir.resolve("atlas");
        CodeAtlasPipeline pipeline = CodeAtlasPipeline.withDiscoveredParsers();
        pipeline.run(repo, configWith(index));

        // Rename a method: stale facts must disappear, new facts must appear.
        Files.writeString(repo.resolve("src/Util.java"), """
                package com.x;
                public class Util {
                    public static int thrice(int v) { return v * 3; }
                }
                """);
        PipelineResult after = pipeline.run(repo, configWith(index));

        assertEquals(1, after.coverage().filesReused(), "only the unchanged file is reused");
        assertEquals(1, after.changes().changed().size());
        assertTrue(after.model().entity("java:method:com.x.Util#thrice(int)").isPresent());
        assertFalse(after.model().entity("java:method:com.x.Util#twice(int)").isPresent(),
                "stale facts from the old version must be gone");
    }

    @Test
    void deletedFileFactsAreRemoved(@TempDir Path repo, @TempDir Path indexDir) throws IOException {
        writeFixture(repo);
        Path index = indexDir.resolve("atlas");
        CodeAtlasPipeline pipeline = CodeAtlasPipeline.withDiscoveredParsers();
        pipeline.run(repo, configWith(index));

        Files.delete(repo.resolve("src/Util.java"));
        PipelineResult after = pipeline.run(repo, configWith(index));

        assertEquals(1, after.changes().removed().size());
        assertFalse(after.model().entity("java:type:com.x.Util").isPresent(),
                "facts from deleted files must not survive");
        assertTrue(after.model().entity("java:type:com.x.Service").isPresent());
    }

    @Test
    void persistedScanSurvivesRestart(@TempDir Path repo, @TempDir Path indexDir) throws IOException {
        writeFixture(repo);
        Path index = indexDir.resolve("atlas");
        PipelineResult result = CodeAtlasPipeline.withDiscoveredParsers().run(repo, configWith(index));

        // "Restart": open the index fresh, without rescanning.
        try (AtlasStore reopened = AtlasStore.atPath(index)) {
            var latest = reopened.latestCompletedScan().orElseThrow();
            assertEquals(result.scanId(), latest.scanKey());
            SoftwareModel loaded = reopened.loadModel();
            assertTrue(loaded.entity("java:type:com.x.Service").isPresent(),
                    "model must be queryable after restart without a rescan");
            assertEquals(result.model().entityCount(), loaded.entityCount());
        }
    }

    @Test
    void failedScanLeavesPreviousCompletedScanReadable(@TempDir Path repo, @TempDir Path indexDir)
            throws IOException {
        writeFixture(repo);
        Path index = indexDir.resolve("atlas");
        CodeAtlasPipeline pipeline = CodeAtlasPipeline.withDiscoveredParsers();
        PipelineResult good = pipeline.run(repo, configWith(index));

        // A scan of a root that disappears fails before any persistence.
        Path gone = repo.resolve("does-not-exist");
        assertThrows(IllegalArgumentException.class, () -> pipeline.run(gone, configWith(index)));

        try (AtlasStore reopened = AtlasStore.atPath(index)) {
            assertEquals(good.scanId(), reopened.latestCompletedScan().orElseThrow().scanKey(),
                    "a failed scan must not replace the last completed scan");
            assertTrue(reopened.loadModel().entity("java:type:com.x.Service").isPresent());
        }
    }

    /** A parser that fails for a reason outside the file, such as a blocked native library. */
    private static final class RecoveringParser implements RepositoryParser {
        private boolean broken = true;
        private int calls;

        @Override
        public String languageId() {
            return "test";
        }

        @Override
        public String displayName() {
            return "Test";
        }

        @Override
        public boolean supports(ParseRequest request) {
            return true;
        }

        @Override
        public ParseResult parse(ParseRequest request) {
            calls++;
            ParseResult.Builder out = ParseResult.builder("test", request.relativePath());
            return broken ? out.issue(ParseIssue.error("unavailable", 0)).build() : out.build();
        }
    }

    @Test
    void failedFileIsParsedAgainAndSuccessfulFileIsReused(@TempDir Path repo, @TempDir Path indexDir)
            throws IOException {
        Files.writeString(repo.resolve("a.txt"), "a");
        PipelineConfig config = configWith(indexDir.resolve("atlas"));
        RecoveringParser parser = new RecoveringParser();
        CodeAtlasPipeline pipeline = new CodeAtlasPipeline(ParserRegistry.of(parser));

        assertEquals(1, pipeline.run(repo, config).coverage().filesFailed());

        parser.broken = false;
        PipelineResult recovered = pipeline.run(repo, config);
        assertEquals(0, recovered.coverage().filesFailed(), "the failure must not come from the cache");
        assertEquals(0, recovered.coverage().filesReused());

        assertEquals(1, pipeline.run(repo, config).coverage().filesReused());
        assertEquals(2, parser.calls);
    }

    private static List<String> ids(SoftwareModel model) {
        return model.entities().stream().map(Entity::id).sorted().toList();
    }
}
