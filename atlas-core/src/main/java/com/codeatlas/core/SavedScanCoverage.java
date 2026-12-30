package com.codeatlas.core;

import com.codeatlas.analysis.AnalysisCoverage;
import com.codeatlas.index.AtlasStore;
import com.codeatlas.index.CachedFileMeta;

import java.nio.file.Path;
import java.util.Collection;

/**
 * The coverage of a saved scan, with the same numbers as in the scan that made the index.
 *
 * <p>Files: the index keeps the result of every file that the scan read.
 *
 * <p>References: the scan saves its counts. They cannot be counted again from the saved edges,
 * because one reference can have up to eight edges, one for each possible target.
 */
public final class SavedScanCoverage {

    /** The index does not say how many files the scan took from an earlier one. */
    public static final int REUSED_FILES_UNKNOWN = -1;

    private SavedScanCoverage() {
    }

    /**
     * The files that the scan found but did not read are not in these numbers. The
     * diagnostics of the scan name them.
     */
    public static AnalysisCoverage of(Path index) {
        try (AtlasStore store = AtlasStore.atPathReadOnly(index)) {
            Collection<CachedFileMeta> files = store.cacheIndex().values();
            LinkStats links = SavedScans.references(store);
            return new AnalysisCoverage(files.size(),
                    count(files, CachedFileMeta.ANALYZED), count(files, CachedFileMeta.SKIPPED),
                    count(files, CachedFileMeta.FAILED), count(files, CachedFileMeta.UNREADABLE),
                    REUSED_FILES_UNKNOWN,
                    (int) files.stream().filter(f -> f.parseStatus().equals(CachedFileMeta.SKIPPED))
                            .map(f -> CodeAtlasPipeline.extensionOf(f.path())).distinct().count(),
                    links.resolved(), links.unresolved(), links.ambiguous());
        }
    }

    private static int count(Collection<CachedFileMeta> files, String status) {
        return (int) files.stream().filter(f -> f.parseStatus().equals(status)).count();
    }
}
