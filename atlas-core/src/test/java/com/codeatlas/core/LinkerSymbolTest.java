package com.codeatlas.core;

import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.EvidenceKeys;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.model.SoftwareModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Links made from {@link EvidenceKeys#SYMBOL_NAME}, and the languages that must not get them. */
class LinkerSymbolTest {

    private final SoftwareModel model = new SoftwareModel();

    private void declare(EntityKind kind, String qualifiedName) {
        model.addEntity(Entity.builder(kind, qualifiedName.substring(qualifiedName.lastIndexOf('.') + 1))
                .qualifiedName(qualifiedName).language("python").build());
    }

    /** Qualified names that a symbol links to. */
    private List<String> targets(RelationshipKind kind, String symbol) {
        model.addRelationship(Relationship.builder(kind, "file:use.py", symbol).resolved(false)
                .attribute(EvidenceKeys.TYPE_NAME, symbol).attribute(EvidenceKeys.SYMBOL_NAME, symbol).build());
        new Linker().link(model);
        return model.relationships().stream().filter(Relationship::resolved)
                .map(r -> model.entity(r.toId()).orElseThrow().qualifiedName()).sorted().toList();
    }

    @Test
    void importReachesASourceRoot() {
        declare(EntityKind.CLASS, "src.flask.app.Flask");
        declare(EntityKind.CLASS, "tests.fake.flask.app.Flask");
        assertEquals(List.of("src.flask.app.Flask"), targets(RelationshipKind.IMPORTS, "flask.app.Flask"));
    }

    @Test
    void importReachesANestedSourceRoot() {
        declare(EntityKind.FUNCTION, "libs.one.src.app.db.connect");
        assertEquals(List.of("libs.one.src.app.db.connect"), targets(RelationshipKind.IMPORTS, "app.db.connect"));
    }

    @Test
    void exactNameWinsOverASourceRoot() {
        declare(EntityKind.FUNCTION, "app.db.connect");
        declare(EntityKind.FUNCTION, "src.app.db.connect");
        assertEquals(List.of("app.db.connect"), targets(RelationshipKind.IMPORTS, "app.db.connect"));
    }

    @Test
    void importOfAnotherPackageStaysUnresolved() {
        declare(EntityKind.FUNCTION, "src.flask.json.loads");
        declare(EntityKind.FUNCTION, "notsrc.json.loads");
        assertEquals(List.of(), targets(RelationshipKind.IMPORTS, "json.loads"));
    }

    @Test
    void wholeModuleImportIsNotAFunction() {
        declare(EntityKind.FUNCTION, "src.time");
        declare(EntityKind.FUNCTION, "app.filters.time");
        assertEquals(List.of(), targets(RelationshipKind.IMPORTS, "time"));
    }

    @Test
    void nameThatDiffersInCaseIsAnotherSymbol() {
        declare(EntityKind.FUNCTION, "app.Run");
        declare(EntityKind.FUNCTION, "src.app.RUN");
        assertEquals(List.of(), targets(RelationshipKind.IMPORTS, "app.run"));
    }

    @Test
    void importNeverReachesAMethod() {
        declare(EntityKind.METHOD, "app.Service.run");
        declare(EntityKind.METHOD, "src.app.Service.run");
        assertEquals(List.of(), targets(RelationshipKind.IMPORTS, "app.Service.run"));
    }

    @Test
    void referenceMayReachAMethod() {
        declare(EntityKind.METHOD, "app.Service._run");
        assertEquals(List.of("app.Service._run"), targets(RelationshipKind.REFERENCES, "app.Service._run"));
    }

    static void writeJavaAndAda(Path repo) throws IOException {
        Files.writeString(repo.resolve("Types.java"), "package com.x;\nclass Job { }\nclass JOB { }\n");
        Files.writeString(repo.resolve("Use.java"), "package com.y;\nimport com.x.Job;\nclass Use { }\n");
        Files.writeString(repo.resolve("tools.ads"),
                "package Tools is\n   generic\n   procedure Gen;\nend Tools;\n");
        Files.writeString(repo.resolve("main.adb"),
                "with Tools;\nprocedure Main is\n   procedure Mine is new Tools.Gen;\nbegin\n   Mine;\nend Main;\n");
    }

    /**
     * Java names ignore case, and an Ada instantiation of a generic subprogram stays
     * unresolved. Both would change if these relationships went through the symbol lookup,
     * because the linker stopped checking for the attribute or a parser began to set it.
     */
    @Test
    void javaAndAdaDoNotUseTheSymbolLookup(@TempDir Path repo) throws IOException {
        writeJavaAndAda(repo);

        SoftwareModel scanned = CodeAtlasPipeline.withDiscoveredParsers()
                .run(repo, PipelineConfig.defaults()).model();

        assertTrue(scanned.entity("ada:procedure:Tools.Gen").isPresent());
        assertEquals(List.of("com.x.Job", "java:type:com.x.JOB", "java:type:com.x.Job"),
                targets(scanned, RelationshipKind.IMPORTS, "file:Use.java"));
        assertEquals(List.of("Tools.Gen"),
                targets(scanned, RelationshipKind.INSTANTIATES, "ada:procedure:Main.Mine"));
        assertTrue(scanned.relationships().stream()
                .noneMatch(r -> r.attributes().containsKey(EvidenceKeys.SYMBOL_NAME)));
    }

    /** Targets of resolved edges, which are entity ids, and of unresolved ones, which are names. */
    private static List<String> targets(SoftwareModel model, RelationshipKind kind, String fromId) {
        return model.relationships().stream().filter(r -> r.kind() == kind && r.fromId().equals(fromId))
                .map(Relationship::toId).sorted().toList();
    }
}
