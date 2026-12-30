package com.codeatlas.cli;

import com.codeatlas.analysis.AnalysisResult;
import com.codeatlas.analysis.ComplexityHotspot;
import com.codeatlas.analysis.DeadCodeCandidate;
import com.codeatlas.analysis.RepositoryMetrics;
import com.codeatlas.core.CodeAtlasPipeline;
import com.codeatlas.core.PipelineConfig;
import com.codeatlas.core.PipelineResult;
import com.codeatlas.index.IndexException;
import com.codeatlas.model.Diagnostic;
import com.codeatlas.model.SafeText;
import com.codeatlas.reporting.ReportBundle;
import com.codeatlas.scanner.ScanOptions;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;
import picocli.CommandLine.Parameters;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * {@code atlas scan <repo>} &mdash; scan a repository, analyse it, and write reports.
 */
@Command(name = "scan",
        mixinStandardHelpOptions = true,
        description = "Scan a repository, build the software model, analyse it and write reports.")
public final class ScanCommand implements Callable<Integer> {

    @ParentCommand
    private AtlasCli parent;

    @Parameters(index = "0", description = "Path to the repository root to analyse.")
    private Path repository;

    @Option(names = {"-o", "--out"}, description = "Output directory for reports (default: ./atlas-report, or "
            + "~/.code-atlas/reports/<repo>-<hash> when that is in the repository). It must be outside the repository.")
    private Path outputDir;

    @Option(names = {"--index"}, description = "Path to the persistent H2 index "
            + "(default: ~/.code-atlas/index/<repo>-<hash>/atlas).")
    private Path indexPath;

    @Option(names = {"--in-memory"}, description = "Use a transient in-memory index (explicit temporary session; "
            + "nothing persists across runs).")
    private boolean inMemory;

    @Option(names = {"--complexity-threshold"}, description = "Cyclomatic complexity threshold (default: 10).")
    private int complexityThreshold = 10;

    @Option(names = {"--min-confidence"}, description = "Minimum dead-code confidence to report, 0-100 (default: 60).")
    private int minConfidence = 60;

    @Option(names = {"--threads"}, description = "Parallel worker threads (default: CPU count).")
    private int threads = 0;

    @Option(names = "--max-file-bytes", description = "Maximum accepted size of one file in bytes.")
    private Long maxFileBytes;

    @Option(names = "--max-files", description = "Maximum number of accepted files.")
    private Integer maxFiles;

    @Option(names = "--max-total-bytes", description = "Maximum aggregate size of accepted files in bytes.")
    private Long maxTotalBytes;

    @Option(names = "--timeout-seconds", description = "Maximum scan and parse duration in seconds.")
    private Long timeoutSeconds;

    @Override
    public Integer call() {
        if (!repository.toFile().isDirectory()) {
            System.err.println("Not a directory: " + repository);
            return 2;
        }

        boolean hardened = parent != null && parent.hardened();
        ScanOptions.Builder scan = AtlasCli.scanOptions(parent);
        try {
            applyResourceOptions(scan, hardened);
        } catch (IllegalArgumentException | ArithmeticException e) {
            System.err.println("Invalid scan limits: " + e.getMessage());
            return 2;
        }
        // Persistent file-backed storage is the default; in-memory only on request.
        Path effectiveIndex;
        Path reportDir;
        try {
            effectiveIndex = inMemory ? null : OutputPlaces.index(indexPath, repository);
            reportDir = OutputPlaces.reports(outputDir, "--out", "atlas-report",
                    IndexLocations.defaultReportFor(repository), repository);
        } catch (OutputPlaces.RefusedPlaceException | IndexException e) {
            System.err.println(e.getMessage());
            return 2;
        }
        if (effectiveIndex != null) {
            try {
                java.nio.file.Files.createDirectories(IndexLocations.indexDirectory(effectiveIndex));
            } catch (java.io.IOException e) {
                System.err.println("Cannot create index directory: " + e.getMessage());
                return 2;
            }
        }
        PipelineConfig config = PipelineConfig.builder()
                .scanOptions(scan.build())
                .complexityThreshold(complexityThreshold)
                .deadCodeMinConfidence(minConfidence)
                .indexPath(effectiveIndex)
                .build();

        System.out.println("Scanning " + repository.toAbsolutePath() + " ...");
        System.out.println(effectiveIndex != null
                ? "Index: " + effectiveIndex.toAbsolutePath()
                : "Index: in-memory (temporary session)");
        PipelineResult result;
        try {
            result = CodeAtlasPipeline.withDiscoveredParsers().run(repository, config);
        } catch (com.codeatlas.scanner.ScanException | IndexException | IllegalStateException e) {
            System.err.println("Scan failed: " + e.getMessage());
            return 3;
        }

        printSummary(result);

        List<Path> written = new ReportBundle().writeAll(result.reportData(), reportDir);
        System.out.println();
        System.out.println("Reports written to " + reportDir + ":");
        written.forEach(p -> System.out.println("  " + p.getFileName()));
        System.out.println();
        System.out.println("Open " + reportDir.resolve("report.html") + " in a browser.");
        return 0;
    }

    private void applyResourceOptions(ScanOptions.Builder scan, boolean hardened) {
        if (threads > 0) {
            enforceHardenedMaximum(hardened, threads, ScanOptions.HARDENED_MAX_THREADS, "threads");
            scan.threads(threads);
        }
        if (maxFileBytes != null) {
            enforceHardenedMaximum(hardened, maxFileBytes,
                    ScanOptions.HARDENED_MAX_FILE_SIZE_BYTES, "max-file-bytes");
            scan.maxFileSizeBytes(maxFileBytes);
        }
        if (maxFiles != null) {
            enforceHardenedMaximum(hardened, maxFiles, ScanOptions.HARDENED_MAX_FILES, "max-files");
            scan.maxFiles(maxFiles);
        }
        if (maxTotalBytes != null) {
            enforceHardenedMaximum(hardened, maxTotalBytes,
                    ScanOptions.HARDENED_MAX_TOTAL_BYTES, "max-total-bytes");
            scan.maxTotalBytes(maxTotalBytes);
        }
        if (timeoutSeconds != null) {
            long millis = Math.multiplyExact(timeoutSeconds, 1000L);
            enforceHardenedMaximum(hardened, millis,
                    ScanOptions.HARDENED_MAX_DURATION_MILLIS, "timeout-seconds");
            scan.maxDurationMillis(millis);
        }
    }

    private static void enforceHardenedMaximum(boolean hardened, long actual, long maximum, String option) {
        if (hardened && actual > maximum) {
            throw new IllegalArgumentException(option + " exceeds the hardened maximum of " + maximum);
        }
    }

    private void printSummary(PipelineResult result) {
        AnalysisResult a = result.analysis();
        RepositoryMetrics m = a.metrics();
        String bar = "-".repeat(52);
        System.out.println();
        System.out.println(bar);
        System.out.printf("  Code Atlas - %s%n", result.reportData().repositoryName());
        System.out.println(bar);
        System.out.printf("  Files ............... %,d%n", m.totalFiles());
        System.out.printf("  Lines (code/total) .. %,d / %,d%n", m.codeLines(), m.totalLines());
        System.out.print("  Languages ........... ");
        System.out.println(m.filesByLanguage().isEmpty() ? "none"
                : m.filesByLanguage().entrySet().stream()
                .map(e -> e.getKey() + ":" + e.getValue()).reduce((x, y) -> x + ", " + y).orElse(""));
        System.out.printf("  Classes/Types ....... %,d%n",
                m.countOf(com.codeatlas.model.EntityKind.CLASS)
                        + m.countOf(com.codeatlas.model.EntityKind.RECORD)
                        + m.countOf(com.codeatlas.model.EntityKind.ENUM)
                        + m.countOf(com.codeatlas.model.EntityKind.TYPE));
        System.out.printf("  Methods/Subprograms . %,d%n",
                m.countOf(com.codeatlas.model.EntityKind.METHOD)
                        + m.countOf(com.codeatlas.model.EntityKind.FUNCTION)
                        + m.countOf(com.codeatlas.model.EntityKind.PROCEDURE));
        System.out.printf("  Complexity hotspots . %,d%n", a.complexityHotspots().size());
        System.out.printf("  Dead-code candidates  %,d (%d%% of units)%n", a.deadCode().size(), a.deadCodePercent());
        var lin = a.lineage().coverage();
        if (lin.endpointsDetected() > 0 || lin.entitiesMappedToTables() > 0
                || !a.lineage().sources().isEmpty()) {
            System.out.printf("  Lineage ............. %d endpoint(s), %d with a store path, %d table(s), %d source/sink(s)%n",
                    lin.endpointsDetected(), lin.endpointsWithStorePath(),
                    a.lineage().stores().size(), a.lineage().sources().size());
        }
        System.out.println(bar);
        var cov = result.coverage();
        System.out.printf("  Scan id ............. %s%n", result.scanId());
        System.out.println("  Coverage:");
        System.out.printf("    Files analyzed .... %,d / %,d  (%,d skipped, %,d failed, %,d reused from cache)%n",
                cov.filesAnalyzed(), cov.filesDiscovered(), cov.filesSkipped(), cov.filesFailed(),
                cov.filesReused());
        System.out.printf("    References resolved %d%%  (%,d resolved, %,d unresolved, %,d ambiguous)%n",
                cov.resolutionRatePercent(), cov.referencesResolved(),
                cov.referencesUnresolved(), cov.referencesAmbiguous());
        System.out.printf("    Scan status ....... %s%n", cov.isPartial() ? "PARTIAL" : "COMPLETE");
        FailedFiles.print(result);
        FailedFiles.printInformation(result);
        var diagnostics = result.model().diagnostics();
        long other = diagnostics.stream().filter(d -> !Diagnostic.isFileGap(d.code())).count();
        if (other > 0) {
            System.out.printf("    Diagnostics ....... %,d (e.g. stable-id collisions)%n", other);
        }
        System.out.println(bar);

        if (!a.complexityHotspots().isEmpty()) {
            System.out.println("  Top complexity:");
            for (ComplexityHotspot h : a.complexityHotspots().stream().limit(3).toList()) {
                System.out.printf("    %-40s %3d  %s%n",
                        truncate(h.qualifiedName(), 40), h.complexity(), SafeText.line(h.location().toString()));
            }
        }
        if (!a.deadCode().isEmpty()) {
            System.out.println("  Top dead-code candidates:");
            for (DeadCodeCandidate c : a.deadCode().stream().limit(3).toList()) {
                System.out.printf("    %-40s %2d%%  %s%n",
                        truncate(c.qualifiedName(), 40), c.confidence(), SafeText.line(c.location().toString()));
            }
        }
    }

    private static String truncate(String s, int max) {
        s = SafeText.line(s);
        return s.length() <= max ? s : SafeText.start(s, max - 1) + "~";
    }
}
