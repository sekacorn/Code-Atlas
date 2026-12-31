package com.codeatlas.ui;

import com.codeatlas.index.AtlasStore;
import com.codeatlas.index.CacheEntry;
import com.codeatlas.index.CachedFileMeta;
import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.model.ResolutionStatus;
import com.codeatlas.model.SoftwareModel;
import com.codeatlas.model.SourceLocation;
import com.codeatlas.tools.AtlasToolApi;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Loads facts of real projects, so the default build can test pages without the Python parser.
 *
 * <p>The files in {@code facts} have names, places and links, but no source text. They come from
 * scans of Click (commit fb0a8e1a) and spring-petclinic (3be767b). Each has everything that a search
 * for one word finds, and all links of one class: "option" and {@code Option}, "owner" and {@code Owner}.
 */
final class Facts {

    private Facts() {
    }

    static AtlasToolApi index(Path dir, String project) throws IOException {
        List<String> lines;
        try (InputStream in = Facts.class.getResourceAsStream("/facts/" + project + ".tsv")) {
            lines = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        }
        SoftwareModel model = new SoftwareModel();
        lines.forEach(line -> add(model, line.split("\t", -1)));
        return index(dir, model);
    }

    static AtlasToolApi index(Path dir, SoftwareModel model) {
        Path index = dir.resolve("atlas");
        try (AtlasStore store = AtlasStore.atPath(index)) {
            store.persistCompletedScan(store.beginScan("scan-facts", "facts", 1), model, Map.of(), files(model),
                    files(model).stream().map(f -> f.meta().path()).collect(Collectors.toSet()),
                    Map.of());
        }
        return AtlasToolApi.open(index);
    }

    /** A scan also saves a result for each file. */
    private static List<CacheEntry> files(SoftwareModel model) {
        return model.entitiesOfKind(EntityKind.FILE).stream().map(f -> new CacheEntry(new CachedFileMeta(
                f.qualifiedName(), "hash", null, null, CachedFileMeta.ANALYZED, 1, 0, 0), List.of(), List.of())).toList();
    }

    private static void add(SoftwareModel model, String[] f) {
        if (f[0].equals("E")) {
            Entity.Builder entity = Entity.builder(EntityKind.valueOf(f[2]), f[3]).id(f[1])
                    .qualifiedName(f[4].isEmpty() ? f[3] : f[4]).language(f[5]);
            if (!f[6].isEmpty()) {
                entity.location(at(f[6]));
            }
            for (int i = 7; i < f.length; i++) {
                entity.attribute(f[i].substring(0, f[i].indexOf('=')), value(f[i]));
            }
            model.addEntity(entity.build());
            return;
        }
        Relationship.Builder link = Relationship.builder(RelationshipKind.valueOf(f[1]), f[2], f[3])
                .status(ResolutionStatus.valueOf(f[4])).resolved(!f[4].equals("UNRESOLVED"));
        if (!f[5].isEmpty()) {
            link.location(at(f[5]));
        }
        for (int i = 6; i < f.length; i++) {
            link.attribute(f[i].substring(0, f[i].indexOf('=')), value(f[i]));
        }
        model.addRelationship(link.build());
    }

    /** "|" separates lines and "~" separates columns. */
    private static String value(String pair) {
        return pair.substring(pair.indexOf('=') + 1).replace('|', '\n').replace('~', '\t');
    }

    private static SourceLocation at(String place) {
        String[] parts = place.split(":", 3);
        return SourceLocation.of(parts[2], Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
    }
}
