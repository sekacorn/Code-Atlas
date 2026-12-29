package com.codeatlas.index;

import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.model.SoftwareModel;
import com.codeatlas.model.SourceLocation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AtlasStoreTest {

    @TempDir
    Path temp;

    /** H2 reads everything after a semicolon as database options. */
    @ParameterizedTest
    @ValueSource(strings = {"atlas;MODE=MySQL", "atlas;", "folder;MODE=MySQL/atlas"})
    void aPathCannotSetDatabaseOptions(String path) throws IOException {
        for (Path index : List.of(temp.resolve(path), Path.of(path))) {
            for (var open : List.<java.util.function.Function<Path, AtlasStore>>of(
                    AtlasStore::atPath, AtlasStore::atPathReadOnly)) {
                IndexException e = assertThrows(IndexException.class, () -> open.apply(index).close());
                assertTrue(e.getMessage().contains("semicolon"), e.getMessage());
            }
        }
        try (var files = Files.list(temp)) {
            assertEquals(List.of(), files.toList());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"atlas", "My Documents/code atlas/index 1", "a,b=c", "100% (#1) & more", "~home/$HOME",
            "{x}[y]!z'q", "\u00fcber/\u65e5\u672c", "dots.in.name", "../up/atlas", "INIT=1"})
    void usualPathsWork(String path) throws IOException {
        // Linux and macOS find ".." only below a folder that exists.
        Path index = Files.createDirectories(temp.resolve("base")).resolve(path);
        try (AtlasStore store = AtlasStore.atPath(index)) {
            store.saveHashes(Map.of("A.java", "h1"));
        }
        assertTrue(Files.isRegularFile(Path.of(index + ".mv.db")), "not where the user asked for it");
        try (AtlasStore store = AtlasStore.atPathReadOnly(index)) {
            assertEquals(1, store.computeChanges(Map.of("A.java", "h1")).unchanged().size());
        }
    }

    @Test
    void roundTripsModel() {
        SoftwareModel model = new SoftwareModel();
        Entity c = Entity.builder(EntityKind.CLASS, "Service").qualifiedName("com.x.Service")
                .language("java").location(SourceLocation.of("Service.java", 1, 40))
                .attribute(Entity.Attributes.CYCLOMATIC_COMPLEXITY, 7).build();
        model.addEntity(c);
        model.addRelationship(Relationship.builder(RelationshipKind.CALLS, c.id(), "other")
                .resolved(false).build());

        try (AtlasStore store = AtlasStore.inMemory()) {
            store.saveModel(model);
            SoftwareModel loaded = store.loadModel();
            assertEquals(1, loaded.entityCount());
            assertEquals(1, loaded.relationshipCount());
            Entity back = loaded.entity(c.id()).orElseThrow();
            assertEquals("com.x.Service", back.qualifiedName());
            assertEquals(7, back.intAttribute(Entity.Attributes.CYCLOMATIC_COMPLEXITY, -1));
        }
    }

    @Test
    void detectsIncrementalChanges() {
        try (AtlasStore store = AtlasStore.inMemory()) {
            store.saveHashes(Map.of("A.java", "h1", "B.java", "h2", "C.java", "h3"));

            ChangeSet changes = store.computeChanges(Map.of(
                    "A.java", "h1",      // unchanged
                    "B.java", "h2new",   // changed
                    "D.java", "h4"));    // added; C.java removed

            assertTrue(changes.unchanged().contains("A.java"));
            assertTrue(changes.changed().contains("B.java"));
            assertTrue(changes.added().contains("D.java"));
            assertTrue(changes.removed().contains("C.java"));
            assertEquals(2, changes.reparseCount());
        }
    }
}
