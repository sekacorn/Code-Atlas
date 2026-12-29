package com.codeatlas.tools;

import com.codeatlas.model.Entity;
import com.codeatlas.model.EvidenceKeys;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.SourceLocation;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Immutable, agent-facing views of model objects. Every view uses stable ids and
 * carries evidence (locations, rule ids, confidence, resolution status) so agent
 * answers can cite their sources. Attribute maps are sorted for deterministic
 * rendering.
 */
public final class Views {

    private Views() {
    }

    /** An entity: identity, classification and evidence. */
    public record EntityView(String stableId, String kind, String name, String qualifiedName,
                             String language, String location, Map<String, String> attributes) {

        public EntityView {
            attributes = java.util.Collections.unmodifiableMap(new TreeMap<>(attributes));
        }

        static EntityView of(Entity e) {
            return new EntityView(e.id(), e.kind().name(), e.name(), e.qualifiedName(), e.language(),
                    e.location().map(SourceLocation::toString).orElse(""),
                    new TreeMap<>(e.attributes()));
        }
    }

    /** An edge with its full evidence metadata. */
    public record EdgeView(String fromId, String toId, String kind, String ruleId, String confidence,
                           String status, boolean inferred, boolean ambiguous, String evidence) {

        static EdgeView of(Relationship r) {
            return new EdgeView(r.fromId(), r.toId(), r.kind().name(),
                    r.attributes().getOrDefault(EvidenceKeys.RULE_ID, ""),
                    r.attributes().getOrDefault(EvidenceKeys.CONFIDENCE, ""),
                    r.status().name(),
                    "true".equals(r.attributes().get(EvidenceKeys.INFERRED)),
                    "true".equals(r.attributes().get(EvidenceKeys.AMBIGUOUS)),
                    r.location().map(SourceLocation::toString).orElse(""));
        }
    }

    /** A neighboring entity together with the edge that connects it. */
    public record NeighborView(EntityView entity, EdgeView edge) {
    }

    /** Source evidence for one entity, including Ada spec/body split when present. */
    public record EvidenceView(String stableId, String location, String specLocation,
                               String bodyLocation, String fileHash, String note) {
    }

    /** A detected reference whose target could not be identified — kept visible. */
    public record UnresolvedReference(String fromId, String targetName, String kind, String location) {
    }

    /**
     * One import with the name the parser recorded, whether or not it was linked. The
     * location is empty when the parser records none, as for Java.
     */
    public record ImportView(String fromId, String importedName, String location) {
    }

    /**
     * A name that the code calls or extends, as the parser recorded it.
     *
     * @param fromId the function, class or module that uses the name
     * @param file   the file of the use
     */
    public record NameUse(String fromId, String name, String file) {
    }

    /** Deterministic change-impact assessment for one entity. */
    public record ImpactView(String targetId,
                             List<NeighborView> directDependents,
                             List<EntityView> indirectDependents,
                             List<NeighborView> databaseImpact,
                             List<String> downstreamLineage,
                             List<String> unresolvedRisks,
                             String limitations) {
        public ImpactView {
            directDependents = List.copyOf(directDependents);
            indirectDependents = List.copyOf(indirectDependents);
            databaseImpact = List.copyOf(databaseImpact);
            downstreamLineage = List.copyOf(downstreamLineage);
            unresolvedRisks = List.copyOf(unresolvedRisks);
        }
    }

    /**
     * What the scan did with one file.
     *
     * @param language the language of the file, or "unknown"
     * @param status   ANALYZED, FAILED, SKIPPED (no parser for this type) or UNREADABLE (not text)
     */
    public record FileResult(String path, String language, String status) {
    }

    /**
     * One class, function or other declaration in a file.
     *
     * @param containerId the stable id of the class or package around it, or ""
     * @param container  the name of the class or package around it, or ""
     * @param isPublic   whether it and the class around it are public
     * @param complexity the cyclomatic complexity, or 0 when this file has no body to measure
     * @param startLine  the first line in this file, or 0 when it is unknown
     * @param endLine    the last line in this file, or 0 when it is unknown
     */
    public record Declaration(String stableId, String kind, String name, String qualifiedName,
                              String containerId, String container, boolean isPublic, int complexity, int startLine, int endLine) {
    }

    /** Headline repository facts for orientation. */
    public record RepositorySummaryView(int totalFiles,
                                        long totalLines,
                                        long codeLines,
                                        Map<String, Integer> filesByLanguage,
                                        Map<String, Integer> entityCounts,
                                        List<String> endpoints,
                                        List<String> dataStores,
                                        List<String> dataSources,
                                        List<String> dataSinks,
                                        int deadCodeCandidates,
                                        int complexityHotspots,
                                        int unresolvedReferences,
                                        int diagnostics) {
        public RepositorySummaryView {
            filesByLanguage = java.util.Collections.unmodifiableMap(new TreeMap<>(filesByLanguage));
            entityCounts = java.util.Collections.unmodifiableMap(new TreeMap<>(entityCounts));
            endpoints = List.copyOf(endpoints);
            dataStores = List.copyOf(dataStores);
            dataSources = List.copyOf(dataSources);
            dataSinks = List.copyOf(dataSinks);
        }
    }
}
