package com.codeatlas.core;

import com.codeatlas.analysis.AnalysisEngine;
import com.codeatlas.analysis.lineage.AdaLineageAnalyzer;
import com.codeatlas.analysis.lineage.LineageAnalyzer;
import com.codeatlas.index.AtlasStore;
import com.codeatlas.model.Deadline;
import com.codeatlas.model.SoftwareModel;
import com.codeatlas.scanner.ScanOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.stream.IntStream;

import static java.util.stream.Collectors.joining;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Files from a stranger can be made to be slow. A scan of them ends soon, or at its time limit. */
class ScanTimeLimitTest {

    @TempDir
    Path repo;

    /** One Ada file with many {@code use} clauses and many calls. */
    private void manyUseClauses(int clauses, int calls) throws IOException {
        Files.writeString(repo.resolve("p.adb"),
                IntStream.range(0, clauses).mapToObj(i -> "with P" + i + "; use P" + i + ";\n").collect(joining())
                        + "procedure P is\nbegin\n"
                        + IntStream.range(0, calls).mapToObj(i -> "   B" + i % 50 + ".C;\n").collect(joining())
                        + "end P;\n");
    }

    @Test
    void manyUseClausesAreNotSlow() throws IOException {
        manyUseClauses(20_000, 40_000);
        assertTimeoutPreemptively(Duration.ofSeconds(25),
                () -> CodeAtlasPipeline.withDiscoveredParsers().run(repo, PipelineConfig.defaults()));
    }

    /** Each call has thousands of possible targets, so the work in the linker is slow for any algorithm. */
    @Test
    void theLimitStopsTheLinker() throws IOException {
        Files.writeString(repo.resolve("A.java"), "class A {\n"
                + IntStream.range(0, 30_000).mapToObj(i -> "  void run(T" + i + " a, int b) { }\n").collect(joining())
                + "  void all() {\n" + "    run(1, 2);\n".repeat(30_000) + "  }\n}\n");
        PipelineConfig config = PipelineConfig.builder()
                .scanOptions(ScanOptions.builder().maxDurationMillis(8_000).build()).build();
        IllegalStateException e = assertTimeoutPreemptively(Duration.ofSeconds(16),
                () -> assertThrows(IllegalStateException.class,
                        () -> CodeAtlasPipeline.withDiscoveredParsers().run(repo, config)));
        assertTrue(e.getMessage().startsWith("Scan duration limit exceeded while "), e.getMessage());
    }

    /** The time can end in the middle of each stage that comes after the parsers. */
    @Test
    void theLimitStopsEachLaterStage() throws IOException {
        LineageFixtures.writeCustomerApp(repo);
        AdaLineageFixtures.writeMissionApp(repo);
        Files.writeString(repo.resolve("pom.xml"), "<project><artifactId>shop</artifactId></project>");
        Map<String, BiConsumer<SoftwareModel, Deadline>> stages = new LinkedHashMap<>();
        stages.put("linking references", new Linker()::link);
        stages.put("assigning build membership", new BuildMembershipLinker()::apply);
        stages.put("analyzing data lineage", (model, deadline) -> new LineageAnalyzer().apply(model, deadline));
        stages.put("analyzing data lineage ", (model, deadline) -> new AdaLineageAnalyzer().apply(model, deadline));
        stages.put("analyzing dependencies", (model, deadline) -> new AnalysisEngine().analyze(model, deadline));
        stages.put("saving the scan", (model, deadline) -> {
            try (AtlasStore store = AtlasStore.inMemory()) {
                store.persistCompletedScan(store.beginScan("a", "b", 1), model, Map.of(), List.of(), Set.of(),
                        Map.of(), deadline);
            }
        });
        SoftwareModel model = CodeAtlasPipeline.withDiscoveredParsers().run(repo, PipelineConfig.defaults()).model();
        stages.forEach((name, stage) -> {
            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> stage.accept(model, Deadline.afterChecks(1)), name);
            assertTrue(e.getMessage().startsWith("Scan duration limit exceeded while "), e.getMessage());
        });
    }
}
