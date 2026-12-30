package com.codeatlas.tools;

import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.EvidenceKeys;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.model.ResolutionStatus;
import com.codeatlas.model.SoftwareModel;
import com.codeatlas.model.SourceLocation;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Which declaration uses which other declaration. Every use is in one of two lists, so the lists
 * cannot contradict each other:
 *
 * <ul>
 *   <li><b>proven:</b> the recorded name can mean only this declaration, see {@link FileLinks}, or
 *       an analyzer recorded the exact target;</li>
 *   <li><b>possible:</b> only the last part of the name agrees, or an analyzer inferred the link.</li>
 * </ul>
 *
 * <p>A use of a member is also a use of the class or the module around it.
 */
public final class NameUses {

    /**
     * @param kind    the kind of the relationship, such as {@code CALLS}, or how the code names it:
     *                {@code HINT}, {@code CHECK}, {@code DECORATOR}, {@code SUBCLASS} or {@code NAME}
     * @param file    the file of the use, or ""
     * @param line    the line of the use, or 0 when the scan has none
     * @param written the full name in the code when it goes through a package, such as {@code click.Option}, or ""
     */
    public record Use(Views.EntityView user, Views.EntityView used, String kind, String file, int line, String written) {
    }

    /** Each list is sorted by file and line. */
    public record Uses(List<Use> proven, List<Use> possible) {
        public Uses {
            proven = List.copyOf(proven);
            possible = List.copyOf(possible);
        }
    }

    /** A package passes a declaration on, so other code can use it with this name. */
    public record PackageName(String name, String file, int line) {
    }

    /** The most declarations that one recorded name can mean in {@link #usedBy}. */
    public static final int MOST_CANDIDATES = 8;

    private static final Set<String> LINKED_LANGUAGES = Set.of("python", "java", "ada");
    private static final Set<EntityKind> CALLABLES = EnumSet.of(EntityKind.METHOD, EntityKind.CONSTRUCTOR,
            EntityKind.FUNCTION, EntityKind.PROCEDURE);
    private static final Set<EntityKind> TYPES = EnumSet.of(EntityKind.CLASS, EntityKind.INTERFACE, EntityKind.ENUM,
            EntityKind.RECORD, EntityKind.TYPE, EntityKind.ANNOTATION, EntityKind.PROTECTED_TYPE);
    /** An analyzer names these exactly. */
    private static final Set<EntityKind> DATA = EnumSet.of(EntityKind.DATABASE_OBJECT, EntityKind.DATA_SOURCE,
            EntityKind.DATA_SINK, EntityKind.ENDPOINT, EntityKind.MODULE);
    private static final Set<RelationshipKind> TYPE_USES = EnumSet.of(RelationshipKind.INHERITS,
            RelationshipKind.IMPLEMENTS, RelationshipKind.REFERENCES, RelationshipKind.INSTANTIATES);
    private static final Set<RelationshipKind> NOT_A_USE = EnumSet.of(RelationshipKind.CONTAINS, RelationshipKind.EXPOSES);

    private final SoftwareModel model;
    private final PythonNames python;
    private final Map<String, List<Use>> provenByUser = new HashMap<>();
    private final Map<String, List<Use>> provenByUsed = new HashMap<>();
    /** Recorded names without proof. A name that certainly comes from a library is not here. */
    private final List<Relationship> open = new ArrayList<>();
    /** Links that an analyzer inferred. */
    private final List<Use> inferred = new ArrayList<>();
    private final Map<String, List<Entity>> callablesByName = new HashMap<>();
    private final Map<String, List<Entity>> typesByName = new HashMap<>();
    private final Map<String, List<PackageName>> packageNames = new HashMap<>();
    private final boolean recordsFullPythonNames;

    NameUses(SoftwareModel model, FileLinks links) {
        this.model = model;
        this.python = links.python();
        for (Entity e : model.entities()) {
            if (LINKED_LANGUAGES.contains(e.language())) {
                Map<String, List<Entity>> index = CALLABLES.contains(e.kind()) ? callablesByName
                        : TYPES.contains(e.kind()) ? typesByName : null;
                if (index != null) {
                    index.computeIfAbsent(key(e.language(), e.name()), k -> new ArrayList<>()).add(e);
                }
            }
        }
        Set<Relationship> proven = Collections.newSetFromMap(new IdentityHashMap<>());
        for (FileLinks.Proof p : links.proofs()) {
            if (proven.add(p.use())) {
                addProven(use(p.use(), p.targetId()));
            }
        }
        boolean fullNames = false;
        for (Relationship r : model.relationships()) {
            String full = r.attributes().get(EvidenceKeys.ABSOLUTE_NAME);
            fullNames |= full != null;
            if (r.resolved()) {
                addAnalyzed(r);
            } else if (!proven.contains(r) && isLinked(r.fromId())
                    && (full == null || !python.isOutside(full, fileOf(r)))) {
                open.add(r);
            }
        }
        recordsFullPythonNames = fullNames;
        for (PythonNames.PassedOn p : python.passedOn()) {
            Entity target = PythonNames.isPackage(p.file()) ? python.find(p.target(), p.file()) : null;
            if (target != null && target.kind() != EntityKind.NAMESPACE) {
                packageNames.computeIfAbsent(target.id(), k -> new ArrayList<>())
                        .add(new PackageName(python.shownIn(p.file(), p.localName()), p.file(), p.line()));
            }
        }
    }

    // ---- questions ----

    /** What uses an entity or one of its members, from outside the entity itself. */
    public Uses usersOf(String id) {
        Set<String> inside = inside(id);
        List<Use> proven = new ArrayList<>();
        inside.forEach(i -> provenByUsed.getOrDefault(i, List.of()).stream()
                .filter(u -> !inside.contains(u.user().stableId())).forEach(proven::add));
        Set<String> targets = new HashSet<>(Set.of(id));
        inside.stream().filter(i -> i.contains(":constructor:")).forEach(targets::add);
        List<Use> possible = new ArrayList<>();
        for (String target : targets) {
            Entity e = model.entity(target).orElse(null);
            for (Relationship r : e == null || !LINKED_LANGUAGES.contains(e.language()) ? List.<Relationship>of() : open) {
                if (!inside.contains(r.fromId()) && candidates(r).contains(e)) {
                    possible.add(use(r, target));
                }
            }
        }
        inferred.stream().filter(u -> targets.contains(u.used().stableId()) && !inside.contains(u.user().stableId()))
                .forEach(possible::add);
        return uses(proven, possible, Use::user);
    }

    /**
     * What an entity and its members use outside the entity itself. A name with more than
     * {@value #MOST_CANDIDATES} candidates, such as {@code __init__}, says nothing and is not in the lists.
     */
    public Uses usedBy(String id) {
        Set<String> inside = inside(id);
        List<Use> proven = new ArrayList<>();
        List<Use> possible = new ArrayList<>();
        Predicate<Use> leaves = u -> u != null && !inside.contains(u.used().stableId());
        inside.forEach(i -> provenByUser.getOrDefault(i, List.of()).stream().filter(leaves).forEach(proven::add));
        open.stream().filter(r -> inside.contains(r.fromId())).map(r -> Map.entry(r, candidates(r)))
                .filter(c -> c.getValue().size() <= MOST_CANDIDATES).forEach(c -> c.getValue().stream()
                .map(e -> use(c.getKey(), e.id())).filter(leaves).forEach(possible::add));
        inferred.stream().filter(u -> inside.contains(u.user().stableId())).filter(leaves).forEach(possible::add);
        return uses(proven, possible, Use::used);
    }

    /** The names of an entity through the packages that pass it on, by name. */
    public List<PackageName> packageNamesOf(String id) {
        return packageNames.getOrDefault(id, List.of());
    }

    /** Whether the scan has the full names of Python calls. Older scans do not, so they prove less. */
    public boolean recordsFullPythonNames() {
        return recordsFullPythonNames;
    }

    // ---- preparation ----

    private void addProven(Use use) {
        if (use != null) {
            provenByUser.computeIfAbsent(use.user().stableId(), k -> new ArrayList<>()).add(use);
            provenByUsed.computeIfAbsent(use.used().stableId(), k -> new ArrayList<>()).add(use);
        }
    }

    /** A link with a known target. The linker makes some of them from a name alone, and those are in {@link #open}. */
    private void addAnalyzed(Relationship r) {
        if (NOT_A_USE.contains(r.kind())) {
            return;
        }
        boolean fromName = r.attributes().containsKey(EvidenceKeys.CALL_NAME)
                || r.attributes().containsKey(EvidenceKeys.TYPE_NAME);
        if (fromName && isLinked(r.fromId())) {
            return;
        }
        Use use = use(r, r.toId());
        if (use == null) {
            return;
        }
        boolean certain = !"true".equals(r.attributes().get(EvidenceKeys.INFERRED))
                && !"true".equals(r.attributes().get(EvidenceKeys.AMBIGUOUS)) && r.status() != ResolutionStatus.INFERRED;
        boolean exact = r.status() == ResolutionStatus.DISCOVERED
                || DATA.contains(EntityKind.valueOf(use.used().kind()))
                || fromName && use.used().qualifiedName().equals(r.attributes().get(EvidenceKeys.TYPE_NAME));
        if (certain && exact) {
            addProven(use);
        } else {
            inferred.add(use);
        }
    }

    /** The declarations that a recorded name can mean when only its last part is known. */
    private List<Entity> candidates(Relationship r) {
        String language = model.entity(r.fromId()).map(Entity::language).orElse("");
        String full = r.attributes().getOrDefault(EvidenceKeys.CALL_NAME,
                r.attributes().getOrDefault(EvidenceKeys.TYPE_NAME, r.toId()));
        String key = key(language, full.substring(full.lastIndexOf('.') + 1));
        if (r.kind() == RelationshipKind.CALLS) {
            List<Entity> found = new ArrayList<>(callablesByName.getOrDefault(key, List.of()));
            if (language.equals("python")) {
                found.addAll(typesByName.getOrDefault(key, List.of()));
            }
            found.removeIf(e -> !acceptsArguments(e, r.attributes().get(EvidenceKeys.ARG_COUNT)));
            return found;
        }
        if (r.kind() == RelationshipKind.IMPORTS && language.equals("python") && !python.isOutside(full, fileOf(r))) {
            List<Entity> found = new ArrayList<>(typesByName.getOrDefault(key, List.of()));
            callablesByName.getOrDefault(key, List.of()).stream().filter(e -> e.kind() == EntityKind.FUNCTION)
                    .forEach(found::add);
            return found;
        }
        return TYPE_USES.contains(r.kind()) ? typesByName.getOrDefault(key, List.of()) : List.of();
    }

    /**
     * Java records the number of arguments, so a method that needs more is not the target. The last
     * parameter can stand for any number of arguments, and the scan does not say when it does.
     */
    private static boolean acceptsArguments(Entity callable, String arguments) {
        String signature = callable.qualifiedName();
        int open = signature.indexOf('(');
        if (arguments == null || open < 0) {
            return true;
        }
        int depth = 0;
        int parameters = signature.indexOf(')', open) == open + 1 ? 0 : 1;
        for (char c : signature.substring(open).toCharArray()) {
            depth += c == '<' ? 1 : c == '>' ? -1 : 0;
            parameters += c == ',' && depth == 0 ? 1 : 0;
        }
        int given = Integer.parseInt(arguments);
        return given == parameters || parameters > 0 && given >= parameters - 1;
    }

    // ---- helpers ----

    /** Upper and lower case are the same in Ada, but not in Python and Java. */
    private static String key(String language, String name) {
        return language + ":" + (language.equals("ada") ? name.toLowerCase(Locale.ROOT) : name);
    }

    private boolean isLinked(String id) {
        return model.entity(id).map(e -> LINKED_LANGUAGES.contains(e.language())).orElse(false);
    }

    /** The entity and everything in it. A module or an Ada package also has the files that declare it. */
    private Set<String> inside(String id) {
        Set<String> all = new HashSet<>();
        Deque<String> next = new ArrayDeque<>(List.of(id));
        boolean unit = model.entity(id).filter(e -> e.kind() == EntityKind.NAMESPACE
                || e.kind() == EntityKind.PACKAGE && e.language().equals("ada")).isPresent();
        if (unit) {
            model.incoming(id).stream().filter(r -> r.kind() == RelationshipKind.CONTAINS
                    && r.fromId().startsWith("file:")).forEach(r -> next.add(r.fromId()));
        }
        while (!next.isEmpty()) {
            String current = next.pop();
            if (all.add(current)) {
                model.outgoing(current).stream().filter(r -> r.kind() == RelationshipKind.CONTAINS)
                        .forEach(r -> next.add(r.toId()));
            }
        }
        return all;
    }

    private String fileOf(Relationship r) {
        return r.location().or(() -> model.entity(r.fromId()).flatMap(Entity::location))
                .map(SourceLocation::filePath).orElse("");
    }

    /** The use, or null when the scan does not have both ends. */
    private Use use(Relationship r, String targetId) {
        Entity from = model.entity(r.fromId()).orElse(null);
        Entity to = model.entity(targetId).orElse(null);
        if (from == null || to == null || from == to) {
            return null;
        }
        String full = r.attributes().get(EvidenceKeys.ABSOLUTE_NAME);
        if (full == null && r.kind() == RelationshipKind.IMPORTS && from.language().equals("python")) {
            full = r.attributes().get(EvidenceKeys.TYPE_NAME);
        }
        String written = full == null || python.shown(full).equals(python.shown(to.qualifiedName())) ? "" : python.shown(full);
        // The form of a name without a call says more than the kind of the relationship.
        String kind = r.attributes().getOrDefault(EvidenceKeys.NAMES_IN_FILE, r.kind().name()).toUpperCase(Locale.ROOT);
        return new Use(Views.EntityView.of(from), Views.EntityView.of(to), kind, fileOf(r),
                r.location().map(SourceLocation::startLine).orElse(0), written);
    }

    /** Sorts and removes repetitions. A pair with a proof is not also in the second list. */
    private static Uses uses(List<Use> proven, List<Use> possible, java.util.function.Function<Use, Views.EntityView> other) {
        Set<String> known = new HashSet<>();
        proven.forEach(u -> known.add(u.user().stableId() + ">" + u.used().stableId()));
        possible.removeIf(u -> u == null || known.contains(u.user().stableId() + ">" + u.used().stableId()));
        return new Uses(sorted(proven, other), sorted(possible, other));
    }

    private static List<Use> sorted(List<Use> uses, java.util.function.Function<Use, Views.EntityView> other) {
        // An analyzer and the parser can record one call each. The one with the line is enough.
        Map<String, Use> distinct = new LinkedHashMap<>();
        uses.stream().sorted(Comparator.comparing(Use::file).thenComparing(Use::line)
                        .thenComparing(u -> other.apply(u).stableId()).thenComparing(Use::kind)
                        .thenComparing(u -> u.used().stableId()))
                .forEach(u -> distinct.putIfAbsent(u.user().stableId() + ">" + u.used().stableId() + ">" + u.line()
                        + ">" + (u.kind().equals("INVOKES") ? "CALLS" : u.kind()), u));
        return List.copyOf(distinct.values());
    }
}
