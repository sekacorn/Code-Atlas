package com.codeatlas.onboarding;

import com.codeatlas.core.Linker;
import com.codeatlas.core.SavedScans;
import com.codeatlas.index.AtlasStore;
import com.codeatlas.index.CacheEntry;
import com.codeatlas.index.CachedFileMeta;
import com.codeatlas.model.Diagnostic;
import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.EvidenceKeys;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.model.SoftwareModel;
import com.codeatlas.model.SourceLocation;
import com.codeatlas.tools.AtlasToolApi;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Loads stored parser facts into an index, so Python onboarding can be tested in the
 * default build, which has no Python parser. A fact is one tab-separated line: names,
 * paths, imports and metrics, but no source text.
 *
 * <p>The files in {@code python-facts} were exported from scans of Flask (commit 49943b5),
 * Click (fb0a8e1a), Requests (c184a0aa), HTTPX (e347fb5e) and Rich (7d148339). A test, docs or
 * example file has only its file and module lines, its imports, and the first call of each name
 * that the source declares.
 */
final class PythonFacts {

    private PythonFacts() {
    }

    static List<String> flask() throws IOException {
        return project("flask");
    }

    static List<String> project(String name) throws IOException {
        try (InputStream in = PythonFacts.class.getResourceAsStream("/python-facts/" + name + ".tsv")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        }
    }

    static AtlasToolApi index(Path dir, List<String> facts) throws IOException {
        SoftwareModel model = model(facts);
        Path index = Files.createDirectories(dir).resolve("atlas");
        try (AtlasStore store = AtlasStore.atPath(index)) {
            long scan = store.beginScan("scan-facts", "facts", facts.size());
            store.persistCompletedScan(scan, model, Map.of(), fileResults(facts), paths(facts),
                    SavedScans.notes(new Linker().link(model(facts)))); // the saved model stays as it is in the facts
        }
        return AtlasToolApi.open(index);
    }

    private static SoftwareModel model(List<String> facts) {
        SoftwareModel model = new SoftwareModel();
        for (String line : facts) {
            add(model, line.split("\t"));
        }
        return model;
    }

    private static Set<String> paths(List<String> facts) {
        return facts.stream().map(f -> f.split("\t")).filter(f -> f[0].equals("file")).map(f -> f[1])
                .collect(Collectors.toSet());
    }

    /** A file with a module line was parsed. A "failed" or "unreadable" line sets another result. */
    private static List<CacheEntry> fileResults(List<String> facts) {
        Set<String> parsed = facts.stream().map(f -> f.split("\t")).filter(f -> f[0].equals("module")).map(f -> f[2])
                .collect(Collectors.toSet());
        return paths(facts).stream().map(path -> new CacheEntry(new CachedFileMeta(path, "hash", null, null,
                facts.contains("failed\t" + path) ? CachedFileMeta.FAILED
                        : facts.contains("unreadable\t" + path) ? CachedFileMeta.UNREADABLE
                        : parsed.contains(path) ? CachedFileMeta.ANALYZED : CachedFileMeta.SKIPPED, 1, 0, 0),
                List.of(), List.of())).toList();
    }

    private static void add(SoftwareModel model, String[] f) {
        switch (f[0]) {
            case "failed", "unreadable" -> {
                // Only the file result says this, see fileResults.
            }
            case "gap" -> model.addDiagnostic(new Diagnostic(f[1], f[2]));
            case "file" -> model.addEntity(Entity.builder(EntityKind.FILE, f[1].substring(f[1].lastIndexOf('/') + 1))
                    .qualifiedName(f[1]).language(f[2]).location(SourceLocation.ofFile(f[1])).build());
            case "module" -> {
                Entity module = python(EntityKind.NAMESPACE, f[1], f[2]).build();
                model.addEntity(module);
                model.addRelationship(Relationship.builder(
                        RelationshipKind.CONTAINS, "file:" + f[2], module.id()).build());
            }
            case "project" -> {
                // Attributes in the form key=value. "|" separates lines and "~" separates columns.
                Entity.Builder project = Entity.builder(EntityKind.PROJECT, f[1]).qualifiedName(f[1])
                        .language("python").location(at(f[1]));
                for (int i = 2; i < f.length; i++) {
                    String[] pair = f[i].split("=", 2);
                    project.attribute(pair[0], pair[1].replace('|', '\n').replace('~', '\t'));
                }
                model.addEntity(project.build());
            }
            case "table" -> model.addEntity(Entity.builder(EntityKind.DATABASE_OBJECT, f[1])
                    .language("sql").location(at(f[2])).build());
            case "class", "function", "method" -> model.addEntity(
                    python(EntityKind.valueOf(f[0].toUpperCase(Locale.ROOT)), f[1], f[2])
                            .attribute(Entity.Attributes.LINES_OF_CODE, f[3])
                            .attribute(Entity.Attributes.CYCLOMATIC_COMPLEXITY, f[4])
                            .attribute(Entity.Attributes.EXTERNALLY_EXPOSED, f[5]).build());
            case "import" -> model.addRelationship(unresolved(RelationshipKind.IMPORTS, "file:" + f[1], f[2], f[3])
                    .attribute(EvidenceKeys.TYPE_NAME, f[2]).build());
            case "call" -> model.addRelationship(unresolved(RelationshipKind.CALLS, f[1], f[2], f[3])
                    .attribute(EvidenceKeys.CALL_NAME, f[2]).build());
            case "extends" -> model.addRelationship(unresolved(RelationshipKind.INHERITS, f[1], f[2], f[3])
                    .attribute(EvidenceKeys.TYPE_NAME, f[2]).build());
            case "inherits" -> model.addRelationship(
                    Relationship.builder(RelationshipKind.INHERITS, f[1], f[2]).location(at(f[3])).build());
            case "declares-main" -> {
                Entity module = Entity.builder(EntityKind.MODULE, f[1]).language("build").location(at(f[3])).build();
                model.addEntity(module);
                model.addRelationship(Relationship.builder(RelationshipKind.DECLARES_MAIN, module.id(), f[2])
                        .location(at(f[3])).build());
            }
            default -> throw new IllegalArgumentException("unknown fact: " + f[0]);
        }
    }

    private static Entity.Builder python(EntityKind kind, String name, String location) {
        return Entity.builder(kind, name.substring(name.lastIndexOf('.') + 1))
                .qualifiedName(name).language("python").location(at(location));
    }

    private static Relationship.Builder unresolved(RelationshipKind kind, String from, String target, String location) {
        return Relationship.builder(kind, from, target).resolved(false).location(at(location));
    }

    private static SourceLocation at(String location) {
        int colon = location.lastIndexOf(':');
        if (colon < 0) {
            return SourceLocation.ofFile(location);
        }
        int line = Integer.parseInt(location.substring(colon + 1));
        return SourceLocation.of(location.substring(0, colon), line, line);
    }
}
