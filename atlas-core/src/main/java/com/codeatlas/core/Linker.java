package com.codeatlas.core;

import com.codeatlas.model.Deadline;
import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.EvidenceKeys;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.model.SoftwareModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Resolves the <em>unresolved</em> relationships that parsers emit (method calls,
 * supertypes, imports, instantiations) into concrete edges between model entities.
 *
 * <p>Parsers run per-file and cannot see other files, so they record a symbolic
 * target name. Once every file is parsed, the Linker matches those names against
 * the merged model and adds resolved edges. It is intentionally conservative:
 * <ul>
 *   <li>overloaded/ambiguous names resolve to <em>all</em> plausible targets, so
 *       downstream dead-code detection never wrongly assumes something is unused;</li>
 *   <li>names that are too ambiguous (more than {@value #MAX_CANDIDATES} matches)
 *       are left unresolved rather than guessed;</li>
 *   <li>original unresolved edges are preserved for auditability.</li>
 * </ul>
 */
public final class Linker {

    private static final Logger log = LoggerFactory.getLogger(Linker.class);
    private static final int MAX_CANDIDATES = 8;

    private static final Set<EntityKind> CALLABLES =
            EnumSet.of(EntityKind.METHOD, EntityKind.CONSTRUCTOR, EntityKind.FUNCTION, EntityKind.PROCEDURE);
    private static final Set<EntityKind> TYPES =
            EnumSet.of(EntityKind.CLASS, EntityKind.INTERFACE, EntityKind.ENUM, EntityKind.RECORD, EntityKind.TYPE);

    public LinkStats link(SoftwareModel model) {
        return link(model, Deadline.NONE);
    }

    public LinkStats link(SoftwareModel model, Deadline deadline) {
        Map<String, List<Entity>> callablesByName = new HashMap<>();
        Map<String, List<Entity>> typesByName = new HashMap<>();
        Map<String, List<Entity>> byQualifiedName = new HashMap<>();
        Map<String, List<Entity>> modulesByKey = new HashMap<>();
        Map<String, List<Entity>> tablesByName = new HashMap<>();

        for (Entity e : model.entities()) {
            byQualifiedName.computeIfAbsent(e.qualifiedName().toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(e);
            if (CALLABLES.contains(e.kind())) {
                callablesByName.computeIfAbsent(e.name().toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(e);
            } else if (TYPES.contains(e.kind())) {
                typesByName.computeIfAbsent(e.name().toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(e);
            } else if (e.kind() == EntityKind.DATABASE_OBJECT) {
                tablesByName.computeIfAbsent(e.name().toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(e);
            } else if (e.kind() == EntityKind.MODULE) {
                // A build dependency may name a module by coordinate (group:artifact)
                // or by bare name (a Gradle/GNAT project), so index both.
                modulesByKey.computeIfAbsent(e.qualifiedName().toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(e);
                modulesByKey.computeIfAbsent(e.name().toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(e);
            }
        }

        AdaPackages ada = new AdaPackages(model, deadline);
        List<Relationship> resolved = new ArrayList<>();
        int edgesAdded = 0;
        int refResolved = 0;
        int refUnresolved = 0;
        int refAmbiguous = 0;
        for (Relationship r : model.relationships()) {
            deadline.check("linking references");
            if (r.resolved()) {
                continue;
            }
            if (AdaPackages.isUseClause(r)) {
                // It names a unit that a with clause names already, so it is no reference of its own.
                ada.unitOf(r).stream().filter(e -> !e.id().equals(r.fromId())).forEach(e -> resolved.add(linked(r, e)));
                continue;
            }
            // Kinds outside this switch (e.g. parser state candidates) are handled
            // by their own analyzers and must not skew the linker's reference stats.
            List<Entity> targets = switch (r.kind()) {
                case CALLS -> AdaPackages.isAda(model, r) ? resolveAdaCall(r, ada, callablesByName)
                        : resolveCall(r, callablesByName);
                // A build-declared main names a compilation unit; it resolves to the
                // subprogram that defines it, exactly like a call target.
                case DECLARES_MAIN -> resolveCall(r, callablesByName);
                case DEPENDS_ON -> resolveModule(r, modulesByKey);
                // A reference out of the schema (a foreign key) names a table, not a
                // type, so it resolves against tables. Scoping this to schema sources
                // keeps ordinary code references from ever matching a table.
                case REFERENCES -> r.fromId().startsWith("sql:")
                        ? resolveTable(r, tablesByName)
                        : resolveType(r, typesByName, byQualifiedName, callablesByName);
                case INSTANTIATES, IMPORTS, RENAMES -> AdaPackages.isAda(model, r) ? ada.unitOf(r)
                        : resolveType(r, typesByName, byQualifiedName, callablesByName);
                case INHERITS, IMPLEMENTS, CONFIGURES ->
                        resolveType(r, typesByName, byQualifiedName, callablesByName);
                default -> null;
            };
            if (targets == null) {
                continue;
            }
            if (targets.isEmpty()) {
                refUnresolved++;
                continue;
            }
            if (targets.size() > MAX_CANDIDATES) {
                refAmbiguous++;
                continue;
            }
            refResolved++;
            for (Entity target : targets) {
                if (!target.id().equals(r.fromId())) {
                    resolved.add(linked(r, target));
                    edgesAdded++;
                }
            }
        }
        model.removeRelationships(r -> !r.resolved() && AdaPackages.isUseClause(r));
        model.addRelationships(resolved);
        log.info("Linker resolved {} references into {} edges ({} unresolved, {} ambiguous)",
                refResolved, edgesAdded, refUnresolved, refAmbiguous);
        return new LinkStats(refResolved, refUnresolved, refAmbiguous);
    }

    /**
     * Carries the original edge's evidence (source location and attributes such as the
     * config key or call name) onto the resolved edge, so resolution never loses provenance.
     */
    private static Relationship linked(Relationship r, Entity target) {
        Relationship.Builder rb = Relationship.builder(r.kind(), r.fromId(), target.id()).resolved(true);
        r.location().ifPresent(rb::location);
        r.attributes().forEach(rb::attribute);
        return rb.build();
    }

    /**
     * A call with a full name reaches only the package in that name. When many subprograms share
     * the last part of the name, one overload in the package is a certain target. Several are not,
     * so the call stays ambiguous.
     */
    private List<Entity> resolveAdaCall(Relationship r, AdaPackages ada, Map<String, List<Entity>> callablesByName) {
        List<Entity> byLastName = resolveCall(r, callablesByName);
        List<Entity> inPackage = ada.calledBy(r);
        return inPackage == null || inPackage.size() > 1 && byLastName.size() > MAX_CANDIDATES ? byLastName : inPackage;
    }

    private List<Entity> resolveCall(Relationship r, Map<String, List<Entity>> callablesByName) {
        String name = r.attributes().getOrDefault("callName", r.toId()).toLowerCase(Locale.ROOT);
        List<Entity> candidates = callablesByName.get(name);
        if (candidates == null) {
            return List.of();
        }
        String argCountStr = r.attributes().get("argCount");
        if (argCountStr == null) {
            return candidates; // Ada: no arity info, match by name
        }
        int argCount = Integer.parseInt(argCountStr);
        List<Entity> byArity = candidates.stream()
                .filter(c -> paramCount(c) < 0 || paramCount(c) == argCount)
                .toList();
        return byArity.isEmpty() ? candidates : byArity;
    }

    /**
     * Resolves a declared build dependency to a module in <em>this</em> repository.
     * A coordinate that matches nothing here stays unresolved — that is the honest
     * signal for a third-party dependency, not a failure.
     */
    private List<Entity> resolveModule(Relationship r, Map<String, List<Entity>> modulesByKey) {
        String target = r.attributes().getOrDefault("typeName", r.toId()).toLowerCase(Locale.ROOT);
        List<Entity> byKey = modulesByKey.get(target);
        if (byKey != null) {
            return byKey;
        }
        // "group:artifact" may still name a local module whose own key is just its name.
        int colon = target.lastIndexOf(':');
        if (colon >= 0) {
            List<Entity> byArtifact = modulesByKey.get(target.substring(colon + 1));
            if (byArtifact != null) {
                return byArtifact;
            }
        }
        return List.of();
    }

    /**
     * Resolves a foreign key to the table it references. A key pointing at a table
     * no file in this repository declares stays unresolved — an honest gap, not a
     * guess at an external schema.
     */
    private List<Entity> resolveTable(Relationship r, Map<String, List<Entity>> tablesByName) {
        String target = r.attributes().getOrDefault("typeName", r.toId()).toLowerCase(Locale.ROOT);
        List<Entity> tables = tablesByName.get(target);
        return tables != null ? tables : List.of();
    }

    private List<Entity> resolveType(Relationship r, Map<String, List<Entity>> typesByName,
                                     Map<String, List<Entity>> byQualifiedName,
                                     Map<String, List<Entity>> callablesByName) {
        String symbol = r.attributes().get(EvidenceKeys.SYMBOL_NAME);
        if (symbol != null) {
            List<Entity> named = resolveSymbol(symbol, r.kind(), byQualifiedName, typesByName, callablesByName);
            if (!named.isEmpty()) {
                return named;
            }
        }
        String typeName = r.attributes().getOrDefault("typeName", r.toId());
        String key = typeName.toLowerCase(Locale.ROOT);
        List<Entity> byQn = byQualifiedName.get(key);
        if (byQn != null) {
            List<Entity> onlyTypes = byQn.stream().filter(e -> TYPES.contains(e.kind())).toList();
            if (!onlyTypes.isEmpty()) {
                return onlyTypes;
            }
        }
        String simple = key.contains(".") ? key.substring(key.lastIndexOf('.') + 1) : key;
        List<Entity> bySimple = typesByName.get(simple);
        return bySimple != null ? bySimple : List.of();
    }

    /**
     * Types and callables whose qualified name is the symbol or, failing that, the symbol
     * below a {@code src} directory: an import names {@code app.db}, but the file may live
     * in {@code src/app/db.py}. Any other prefix is a different package, so {@code json.loads}
     * is not {@code src.flask.json.loads}. Unlike the rest of the linker this respects case,
     * and an import never reaches a method, because no language can import one.
     */
    private List<Entity> resolveSymbol(String symbol, RelationshipKind kind,
                                       Map<String, List<Entity>> byQualifiedName,
                                       Map<String, List<Entity>> typesByName,
                                       Map<String, List<Entity>> callablesByName) {
        int dot = symbol.lastIndexOf('.');
        if (dot < 0) {
            return List.of(); // a whole module, not something declared in one
        }
        List<Entity> exact = byQualifiedName.getOrDefault(symbol.toLowerCase(Locale.ROOT), List.of()).stream()
                .filter(e -> e.qualifiedName().equals(symbol) && isSymbolTarget(e, kind)).toList();
        if (!exact.isEmpty()) {
            return exact;
        }
        String simple = symbol.substring(dot + 1).toLowerCase(Locale.ROOT);
        String underSrc = "src." + symbol;
        return Stream.concat(typesByName.getOrDefault(simple, List.of()).stream(),
                        callablesByName.getOrDefault(simple, List.of()).stream())
                .filter(e -> e.qualifiedName().equals(underSrc) || e.qualifiedName().endsWith("." + underSrc))
                .filter(e -> isSymbolTarget(e, kind)).toList();
    }

    private static boolean isSymbolTarget(Entity e, RelationshipKind kind) {
        return TYPES.contains(e.kind())
                || CALLABLES.contains(e.kind())
                && !(kind == RelationshipKind.IMPORTS && e.kind() == EntityKind.METHOD);
    }

    /** Parameter count parsed from a callable's signature attribute, or -1 if unknown. */
    private int paramCount(Entity callable) {
        String sig = callable.attribute(Entity.Attributes.SIGNATURE).orElse(null);
        if (sig == null) {
            return -1;
        }
        int open = sig.indexOf('(');
        int close = sig.lastIndexOf(')');
        if (open < 0 || close <= open + 1) {
            return open >= 0 && close == open + 1 ? 0 : -1;
        }
        String params = sig.substring(open + 1, close).trim();
        if (params.isEmpty()) {
            return 0;
        }
        return (int) params.chars().filter(c -> c == ',').count() + 1;
    }
}
