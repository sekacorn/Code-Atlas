package com.codeatlas.core;

import com.codeatlas.index.AtlasStore;
import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.SoftwareModel;

import java.nio.file.Path;

/**
 * Counts the references of a saved scan in the same way as a new scan.
 *
 * <p>A new scan counts each reference once. A saved scan has only the edges, and one
 * reference can have up to eight edges, one for each possible target. A count of edges is
 * therefore too high. This class runs the {@link Linker} again on the saved references,
 * so the result is the same as in the scan that made the index.
 */
public final class SavedScanReferences {

    private SavedScanReferences() {
    }

    public static LinkStats count(Path index) {
        try (AtlasStore store = AtlasStore.atPathReadOnly(index)) {
            SoftwareModel saved = store.loadModel();
            SoftwareModel unlinked = new SoftwareModel();
            unlinked.addEntities(saved.entities().stream().filter(e -> !addedAfterLinking(e)).toList());
            unlinked.addRelationships(saved.relationships().stream().filter(r -> !r.resolved()).toList());
            return new Linker().link(unlinked);
        }
    }

    /**
     * A table that only a Java class names. The lineage analysis adds it after the linker has run,
     * so no reference of the new scan could reach it. Only a table from an SQL file has a location.
     */
    private static boolean addedAfterLinking(Entity entity) {
        return entity.kind() == EntityKind.DATABASE_OBJECT && entity.location().isEmpty();
    }
}
