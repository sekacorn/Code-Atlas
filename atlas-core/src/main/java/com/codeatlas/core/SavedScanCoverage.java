package com.codeatlas.core;

import com.codeatlas.analysis.AnalysisCoverage;
import com.codeatlas.index.AtlasStore;
import com.codeatlas.index.CachedFileMeta;
import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.SoftwareModel;

import java.nio.file.Path;
import java.util.Collection;

/**
 * The coverage of a saved scan, with the same numbers as in the scan that made the index.
 *
 * <p>Files: the index keeps the result of every file that the scan read.
 *
 * <p>References: a new scan counts each reference once. A saved scan has only the edges, and one
 * reference can have up to eight edges, one for each possible target. A count of edges is
 * therefore too high. This class runs the {@link Linker} again on the saved references.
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
            return of(store.cacheIndex().values(), store.loadModel());
        }
    }

    /** The same numbers, for a caller that has already loaded the model. The model does not change. */
    public static AnalysisCoverage of(Collection<CachedFileMeta> files, SoftwareModel model) {
        LinkStats links = references(model);
        return new AnalysisCoverage(files.size(),
                count(files, CachedFileMeta.ANALYZED), count(files, CachedFileMeta.SKIPPED),
                count(files, CachedFileMeta.FAILED), count(files, CachedFileMeta.UNREADABLE),
                REUSED_FILES_UNKNOWN,
                (int) files.stream().filter(f -> f.parseStatus().equals(CachedFileMeta.SKIPPED))
                        .map(f -> CodeAtlasPipeline.extensionOf(f.path())).distinct().count(),
                links.resolved(), links.unresolved(), links.ambiguous());
    }

    private static int count(Collection<CachedFileMeta> files, String status) {
        return (int) files.stream().filter(f -> f.parseStatus().equals(status)).count();
    }

    private static LinkStats references(SoftwareModel saved) {
        SoftwareModel unlinked = new SoftwareModel();
        unlinked.addEntities(saved.entities().stream().filter(e -> !addedAfterLinking(e)).toList());
        unlinked.addRelationships(saved.relationships().stream().filter(r -> !r.resolved()).toList());
        return new Linker().link(unlinked);
    }

    /**
     * A table that only a Java class names. The lineage analysis adds it after the linker has run,
     * so no reference of the new scan could reach it. Only a table from an SQL file has a location.
     */
    private static boolean addedAfterLinking(Entity entity) {
        return entity.kind() == EntityKind.DATABASE_OBJECT && entity.location().isEmpty();
    }
}
