package com.codeatlas.core;

import com.codeatlas.model.Deadline;
import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.EvidenceKeys;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.model.SoftwareModel;
import com.codeatlas.model.SourceLocation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Finds the package of this repository that a name in Ada code stands for.
 *
 * <p>It follows the rules of the language: the scopes around the name from the inside to the
 * outside, renamed packages, and {@code use} clauses. A library unit is visible only when a
 * {@code with} clause names it. A name is never matched by its last part alone, because
 * {@code Ada.Strings} and {@code GNATCOLL.Strings} are different packages. When the rules give
 * no answer, or more than one, there is no link.
 */
final class AdaPackages {

    /**
     * What a name stands for.
     *
     * @param entity  the unit in this repository, or null
     * @param outside the name is a unit from a {@code with} clause that this repository does not have
     */
    record Found(Entity entity, boolean outside) {
    }

    /** {@code package Name renames Target;} as one file has it. */
    private record Renaming(String target, String scope, String file) {
    }

    private record Use(String name, String scope) {
    }

    /** The {@code use} clauses of one file. Each is resolved once, with the help of those before it. */
    private static final class Uses {
        final Set<Use> clauses = new LinkedHashSet<>();
        /** The full name of each package that a clause opens, and the scopes where it does that. */
        final Map<String, Set<String>> opened = new HashMap<>();
        boolean resolved;
    }

    private static final Found NOTHING = new Found(null, false);
    private static final Found OUTSIDE = new Found(null, true);
    /** The longest row of renamings of renamings. */
    private static final int MOST_RENAMINGS = 50;

    private final SoftwareModel model;
    private final Deadline deadline;
    private final Map<String, Entity> packages = new HashMap<>();
    /** The full names of all packages that have the same last name. */
    private final Map<String, List<String>> packagesByLastName = new HashMap<>();
    /** Procedures and functions by full name without the parameters. */
    private final Map<String, List<Entity>> subprograms = new HashMap<>();
    /** Everything else that has a name, because it can hide a package. */
    private final Set<String> others = new HashSet<>();
    private final Map<String, List<Renaming>> renamings = new HashMap<>();
    /** The full name of what a renaming stands for, or nothing. This also ends a renaming of itself. */
    private final Map<Renaming, String> renamed = new HashMap<>();
    private final Map<String, String> genericOf = new HashMap<>();
    private final Map<String, String> fileOfInstance = new HashMap<>();
    private final Map<String, Uses> usesByFile = new HashMap<>();
    private final Map<String, Set<String>> withsByFile = new HashMap<>();
    /** For each entity directly in a file, the files. */
    private final Map<String, Set<String>> filesOfUnit = new HashMap<>();
    private final Map<String, Set<String>> unitsOfFile = new HashMap<>();
    /** Entities that are inside another entity. */
    private final Set<String> nested = new HashSet<>();
    private final Map<String, Set<String>> visibleByFile = new HashMap<>();
    private final Map<String, Map<String, List<String>>> visibleByLastName = new HashMap<>();

    AdaPackages(SoftwareModel model, Deadline deadline) {
        this.model = model;
        this.deadline = deadline;
        for (Entity e : model.entities()) {
            if (!e.language().equals("ada") || e.kind() == EntityKind.FILE) {
                continue;
            }
            String name = withoutParameters(lower(e.qualifiedName()));
            switch (e.kind()) {
                case PACKAGE -> packages.put(name, e);
                case PROCEDURE, FUNCTION -> subprograms.computeIfAbsent(name, k -> new ArrayList<>()).add(e);
                default -> others.add(name);
            }
        }
        packages.keySet().forEach(name -> packagesByLastName.computeIfAbsent(afterLast(name), k -> new ArrayList<>()).add(name));
        for (Relationship r : model.relationships()) {
            if (r.resolved() && r.kind() != RelationshipKind.CONTAINS || !isAda(r)) {
                continue;
            }
            switch (r.kind()) {
                case CONTAINS -> readContained(r);
                case IMPORTS -> readClause(r);
                case RENAMES -> readRenaming(r);
                case INSTANTIATES -> {
                    genericOf.put(r.fromId(), name(r));
                    fileOfInstance.put(r.fromId(), fileOf(r));
                }
                default -> {
                }
            }
        }
    }

    // ---- questions ----

    static boolean isAda(SoftwareModel model, Relationship r) {
        return model.entity(r.fromId()).filter(e -> e.language().equals("ada")).isPresent();
    }

    static boolean isUseClause(Relationship r) {
        return r.kind() == RelationshipKind.IMPORTS && "use".equals(r.attributes().get(EvidenceKeys.CLAUSE));
    }

    /** The unit in a {@code with} or {@code use} clause, a renaming or an instance. */
    List<Entity> unitOf(Relationship r) {
        String name = lower(name(r));
        String file = fileOf(r);
        if (r.kind() == RelationshipKind.IMPORTS && !isUseClause(r)) {
            return only(libraryUnit(name, file, 0));
        }
        String scope = scopeOf(r);
        Found found = find(name, scope, file);
        if (found.entity() != null || r.kind() != RelationshipKind.RENAMES || name.indexOf('.') < 0) {
            return only(found);
        }
        // The renaming of a subprogram. Without its parameters, only a single one is certain.
        List<Entity> targets = subprogramsIn(find(beforeLast(name), scope, file), afterLast(name), 0);
        return targets.size() == 1 ? targets : List.of();
    }

    /**
     * What a call with a full name such as {@code Traces.Trace} reaches: every overload of the name
     * in that package. Null when the name before the last point is no known package.
     */
    List<Entity> calledBy(Relationship call) {
        String name = lower(call.attributes().getOrDefault(EvidenceKeys.QUALIFIED_CALL_NAME, ""));
        if (name.indexOf('.') < 0 || call.attributes().containsKey(EvidenceKeys.QUALIFIER_IS_OBJECT)) {
            return null;
        }
        Found found = find(beforeLast(name), scopeOf(call), fileOf(call));
        return found.outside() ? List.of() : found.entity() == null ? null
                : subprogramsIn(found, afterLast(name), 0);
    }

    // ---- names ----

    /** The subprograms with this name in a package. The code of an instance is in its generic package. */
    private List<Entity> subprogramsIn(Found found, String name, int steps) {
        if (found.entity() == null || found.entity().kind() != EntityKind.PACKAGE || steps > MOST_RENAMINGS) {
            return List.of();
        }
        String full = lower(found.entity().qualifiedName());
        List<Entity> own = subprograms.get(full + "." + name);
        if (own != null) {
            return own;
        }
        String id = found.entity().id();
        String file = fileOfInstance.getOrDefault(id, "");
        Renaming renaming = renamingIn(full, name, "");
        if (renaming != null && renaming.target().indexOf('.') > 0) {
            Found target = find(beforeLast(renaming.target()), full, renaming.file());
            List<Entity> targets = subprogramsIn(target, afterLast(renaming.target()), steps + 1);
            return targets.size() == 1 ? targets : List.of();
        }
        return genericOf.containsKey(id)
                ? subprogramsIn(find(lower(genericOf.get(id)), scopeAround(full), file), name, steps + 1) : List.of();
    }

    private Found find(String name, String scope, String file) {
        return find(name, scope, file, 0);
    }

    private Found find(String name, String scope, String file, int steps) {
        if (steps > MOST_RENAMINGS || name.isEmpty()) {
            return NOTHING;
        }
        deadline.check("linking references");
        int point = name.indexOf('.');
        String first = point < 0 ? name : name.substring(0, point);
        String rest = point < 0 ? "" : name.substring(point + 1);
        for (String around = scope; ; around = scopeAround(around)) {
            String full = around.isEmpty() ? first : around + "." + first;
            Renaming renaming = renamingIn(around, first, file);
            if (renaming != null && (!around.isEmpty() || visible(file).contains(full))) {
                return inside(renamed(renaming, steps), rest, file, steps);
            }
            if (isPackage(full, file) || visible(file).contains(full) && !isDeclared(around, full)) {
                return inside(full, rest, file, steps);
            }
            if (!around.isEmpty() && isDeclared(around, full)) {
                return NOTHING; // something that is no package has this name here
            }
            if (around.isEmpty()) {
                break;
            }
        }
        return throughUse(first, rest, scope, file, steps);
    }

    /** A package that is visible only because a {@code use} clause names the package around it. */
    private Found throughUse(String first, String rest, String scope, String file, int steps) {
        Map<String, Set<String>> opened = openedIn(file, steps);
        if (opened.isEmpty()) {
            return NOTHING;
        }
        // Few packages have this last name, but a file can have thousands of use clauses.
        String found = null;
        List<String> visible = visibleByLastName.computeIfAbsent(file, f -> byLastName(visible(f)))
                .getOrDefault(first, List.of());
        for (List<String> names : List.of(packagesByLastName.getOrDefault(first, List.of()), visible)) {
            for (String full : names) {
                deadline.check("linking references");
                if (!full.equals(found) && isOpen(opened.get(beforeLast(full)), scope)
                        && (names == visible || isPackage(full, file))) {
                    if (found != null) {
                        return NOTHING; // two packages, so neither is certain
                    }
                    found = full;
                }
            }
        }
        return found == null ? NOTHING : inside(found, rest, file, steps);
    }

    private static Map<String, List<String>> byLastName(Set<String> names) {
        Map<String, List<String>> all = new HashMap<>();
        names.forEach(name -> all.computeIfAbsent(afterLast(name), k -> new ArrayList<>()).add(name));
        return all;
    }

    /** Whether a clause in this scope, or in a scope around it, opens the package. */
    private static boolean isOpen(Set<String> scopesOfClauses, String scope) {
        if (scopesOfClauses == null) {
            return false;
        }
        if (scopesOfClauses.contains("") || scopesOfClauses.contains(scope)) {
            return true;
        }
        for (int point = scope.indexOf('.'); point >= 0; point = scope.indexOf('.', point + 1)) {
            if (scopesOfClauses.contains(scope.substring(0, point))) {
                return true;
            }
        }
        return false;
    }

    private Map<String, Set<String>> openedIn(String file, int steps) {
        Uses uses = usesByFile.get(file);
        if (uses == null) {
            return Map.of();
        }
        if (!uses.resolved) {
            uses.resolved = true; // so that a clause sees only the clauses before it
            for (Use use : uses.clauses) {
                Found used = find(use.name(), use.scope(), file, steps + 1);
                if (used.entity() != null || visible(file).contains(use.name())) {
                    // Without an entity it is outside the repository, or only its children show it.
                    String full = used.entity() != null ? lower(used.entity().qualifiedName()) : use.name();
                    uses.opened.computeIfAbsent(full, k -> new HashSet<>()).add(use.scope());
                }
            }
        }
        return uses.opened;
    }

    /** Follows the rest of a name from a package, or from the beginning of the name of a library unit. */
    private Found inside(String start, String rest, String file, int steps) {
        if (start == null) {
            return NOTHING;
        }
        String current = start;
        for (String next : rest.isEmpty() ? new String[0] : rest.split("\\.")) {
            if (isOutside(current, file)) {
                return OUTSIDE;
            }
            Renaming renaming = renamingIn(current, next, file);
            String full = current + "." + next;
            if (renaming != null) {
                current = renamed(renaming, steps);
                if (current == null) {
                    return NOTHING;
                }
            } else if (isPackage(full, file) || visible(file).contains(full)) {
                current = full;
            } else {
                return NOTHING;
            }
        }
        if (isOutside(current, file)) {
            return OUTSIDE;
        }
        Renaming library = packages.containsKey(current) ? null : renamingIn("", current, file);
        if (library != null) {
            current = renamed(library, steps);
        }
        return current != null && packages.containsKey(current) ? certain(packages.get(current)) : NOTHING;
    }

    /** The full name of a renamed package, or null. */
    private String renamed(Renaming renaming, int steps) {
        String known = renamed.putIfAbsent(renaming, "");
        if (known == null) {
            Found target = find(renaming.target(), renaming.scope(), renaming.file(), steps + 1);
            known = target.entity() != null ? lower(target.entity().qualifiedName())
                    : target.outside() ? renaming.target() : "";
            renamed.put(renaming, known);
        }
        return known.isEmpty() ? null : known;
    }

    /** The renaming in a scope. Another file can have it too, but then all files must agree. */
    private Renaming renamingIn(String scope, String name, String file) {
        List<Renaming> all = renamings.getOrDefault(scope + ">" + name, List.of());
        Renaming here = null;
        Set<String> targets = new HashSet<>();
        for (Renaming r : all) {
            targets.add(r.target());
            here = r.file().equals(file) ? r : here;
        }
        // The same name in the subprograms of two files, such as two programs "Test", means nothing.
        boolean shared = scope.isEmpty() || packages.containsKey(scope) && !isInSubprogram(scope);
        return here != null ? here : shared && targets.size() == 1 ? all.get(0) : null;
    }

    private Found libraryUnit(String name, String file, int steps) {
        Entity unit = packages.get(name);
        if (unit != null && !nested.contains(unit.id())) {
            return certain(unit);
        }
        List<Entity> units = subprograms.getOrDefault(name, List.of()).stream()
                .filter(e -> filesOfUnit.containsKey(e.id()) && !nested.contains(e.id())).toList();
        if (units.size() == 1) {
            return certain(units.get(0));
        }
        Renaming renaming = units.isEmpty() ? renamingIn("", name, file) : null;
        return renaming == null ? NOTHING : find(renaming.target(), "", renaming.file(), steps + 1);
    }

    // ---- what a file can see ----

    /** Whether this package exists and the file can name it. */
    private boolean isPackage(String full, String file) {
        Entity e = packages.get(full);
        if (e == null) {
            return false;
        }
        if (!nested.contains(e.id())) {
            return visible(file).contains(full);
        }
        // Two programs with the same name have one entity, so the file must be the right one.
        return !isInSubprogram(full) || isDeclaredIn(e, file);
    }

    /** A unit that a {@code with} clause names exactly, and that is not in this repository. */
    private boolean isOutside(String full, String file) {
        return withsOf(file).contains(full) && !packages.containsKey(full) && !subprograms.containsKey(full)
                && !renamings.containsKey(">" + full);
    }

    private final Map<String, Set<String>> allWiths = new HashMap<>();

    /**
     * The {@code with} clauses that count for a file: its own, those of its specification, and
     * those of the units around it. {@code package body A.B} sees everything that {@code A} names.
     */
    private Set<String> withsOf(String file) {
        return allWiths.computeIfAbsent(file, f -> {
            Set<String> withs = new LinkedHashSet<>(withsByFile.getOrDefault(f, Set.of()));
            Set<String> read = new HashSet<>(Set.of(f));
            for (String unit : unitsOfFile.getOrDefault(f, Set.of())) {
                for (String around = unit; !around.isEmpty(); around = scopeAround(around)) {
                    deadline.check("linking references");
                    Entity e = packages.get(around);
                    List<Entity> units = e != null ? List.of(e) : subprograms.getOrDefault(around, List.of());
                    for (Entity other : units) {
                        Set<String> files = filesOfUnit.getOrDefault(other.id(), Set.of());
                        long bodies = files.stream().filter(x -> !x.endsWith(".ads")).count();
                        files.stream().filter(x -> (x.endsWith(".ads") || bodies == 1) && read.add(x))
                                .forEach(x -> withs.addAll(withsByFile.getOrDefault(x, Set.of())));
                    }
                }
            }
            return withs;
        });
    }

    /** All library units that a file can name. To name {@code A.B} makes {@code A} visible too. */
    private Set<String> visible(String file) {
        Set<String> known = visibleByFile.get(file);
        if (known == null) {
            known = new HashSet<>();
            Set<String> names = new HashSet<>(withsOf(file));
            names.addAll(unitsOfFile.getOrDefault(file, Set.of()));
            for (String name : names) {
                for (String around = name; !around.isEmpty(); around = scopeAround(around)) {
                    known.add(around);
                }
            }
            visibleByFile.put(file, known);
        }
        return known;
    }

    /** At the top of a file only units count. The formal types of a generic unit are there too. */
    private boolean isDeclared(String scope, String full) {
        return !scope.isEmpty() && others.contains(full) || subprograms.containsKey(full);
    }

    private boolean isInSubprogram(String full) {
        for (String around = scopeAround(full); !around.isEmpty(); around = scopeAround(around)) {
            if (subprograms.containsKey(withoutParameters(around))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDeclaredIn(Entity e, String file) {
        return e.location().filter(l -> l.filePath().equals(file)).isPresent()
                || e.attribute(Entity.Attributes.SPEC_LOCATION).filter(l -> l.startsWith(file + ":")).isPresent()
                || e.attribute(Entity.Attributes.BODY_LOCATION).filter(l -> l.startsWith(file + ":")).isPresent();
    }

    /**
     * A unit that files in two directories declare is two units with one name, for example in two
     * test programs. Files in one directory are the same unit for different systems.
     */
    private Found certain(Entity unit) {
        Set<String> files = filesOfUnit.getOrDefault(unit.id(), Set.of());
        boolean hasSpec = files.stream().anyMatch(f -> f.endsWith(".ads"));
        long directories = files.stream().filter(f -> !hasSpec || f.endsWith(".ads"))
                .map(f -> f.substring(0, f.lastIndexOf('/') + 1)).distinct().count();
        return directories > 1 ? NOTHING : new Found(unit, false);
    }

    // ---- preparation ----

    private void readContained(Relationship r) {
        if (r.fromId().startsWith("file:")) {
            String file = r.fromId().substring("file:".length());
            filesOfUnit.computeIfAbsent(r.toId(), k -> new TreeSet<>()).add(file);
            model.entity(r.toId()).ifPresent(e -> unitsOfFile.computeIfAbsent(file, k -> new TreeSet<>())
                    .add(withoutParameters(lower(e.qualifiedName()))));
        } else {
            nested.add(r.toId());
        }
    }

    private void readClause(Relationship r) {
        if (isUseClause(r)) {
            usesByFile.computeIfAbsent(fileOf(r), k -> new Uses()).clauses.add(new Use(lower(name(r)), scopeOf(r)));
        } else {
            withsByFile.computeIfAbsent(fileOf(r), k -> new LinkedHashSet<>()).add(lower(name(r)));
        }
    }

    private void readRenaming(Relationship r) {
        String local = r.attributes().get(EvidenceKeys.LOCAL_NAME);
        if (local != null) {
            String scope = scopeOf(r);
            renamings.computeIfAbsent(scope + ">" + lower(local), k -> new ArrayList<>())
                    .add(new Renaming(lower(name(r)), scope, fileOf(r)));
        }
    }

    private boolean isAda(Relationship r) {
        return isAda(model, r);
    }

    /** The full name of the unit around a relationship, or nothing at the top of a file. */
    private String scopeOf(Relationship r) {
        Entity from = model.entity(r.fromId()).orElse(null);
        if (from == null || from.kind() == EntityKind.FILE) {
            return "";
        }
        String full = lower(from.qualifiedName());
        return r.kind() == RelationshipKind.INSTANTIATES ? scopeAround(full) : full;
    }

    private String fileOf(Relationship r) {
        if (r.fromId().startsWith("file:")) {
            return r.fromId().substring("file:".length());
        }
        return r.location().or(() -> model.entity(r.fromId()).flatMap(Entity::location))
                .map(SourceLocation::filePath).orElse("");
    }

    private static List<Entity> only(Found found) {
        return found.entity() == null ? List.of() : List.of(found.entity());
    }

    private static String name(Relationship r) {
        return r.attributes().getOrDefault(EvidenceKeys.TYPE_NAME, r.toId());
    }

    private static String lower(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    private static String beforeLast(String name) {
        return name.substring(0, Math.max(0, name.lastIndexOf('.')));
    }

    private static String afterLast(String name) {
        return name.substring(name.lastIndexOf('.') + 1);
    }

    private static String withoutParameters(String name) {
        if (!name.endsWith(")")) {
            return name;
        }
        int depth = 0;
        for (int i = name.length() - 1; i >= 0; i--) {
            depth += name.charAt(i) == ')' ? 1 : name.charAt(i) == '(' ? -1 : 0;
            if (depth == 0) {
                return name.substring(0, i);
            }
        }
        return name;
    }

    /** {@code A.B} for {@code A.B.C(X.Y)}. A point between parentheses belongs to a parameter. */
    private static String scopeAround(String name) {
        int depth = 0;
        for (int i = name.length() - 1; i >= 0; i--) {
            char c = name.charAt(i);
            depth += c == ')' ? 1 : c == '(' ? -1 : 0;
            if (c == '.' && depth <= 0) {
                return name.substring(0, i);
            }
        }
        return "";
    }
}
