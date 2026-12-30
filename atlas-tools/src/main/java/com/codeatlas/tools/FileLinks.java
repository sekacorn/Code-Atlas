package com.codeatlas.tools;

import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.EvidenceKeys;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.model.SoftwareModel;
import com.codeatlas.model.SourceLocation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Which file uses which other file, from exact names only.
 *
 * <p>The linker is generous on purpose: a call by a common name reaches every callable with
 * that name, so that dead-code detection is safe. Between files this gives false links. This
 * class therefore starts again from the names that the parsers recorded. If a name can mean
 * more than one file, or something outside the repository, there is no link. So a link here is
 * a fact, but a real link can be missing.
 *
 * <ul>
 *   <li><b>Python:</b> an import whose full name is a module of the repository, or a name in
 *       such a module.</li>
 *   <li><b>Java:</b> an import whose full name is a type of the repository, and a type of the
 *       same package that a declaration names. Imports with {@code *} give no link.</li>
 *   <li><b>Ada:</b> a {@code with} clause whose full name is a library unit with one
 *       specification, and a package body with its specification.</li>
 * </ul>
 */
public final class FileLinks {

    /** Why one file uses another. */
    public enum Kind {
        /** An import, or a {@code with} clause in Ada. */
        IMPORT,
        /** A Java type of the same package, which needs no import. */
        SAME_PACKAGE,
        /** An Ada package body uses the specification of the package. */
        SPECIFICATION
    }

    /** @param line the line of the name, or 0 when the parser records none, as for Java imports */
    public record Reason(Kind kind, String name, int line) {
    }

    /** One file uses another. There is at least one reason. */
    public record Link(String from, String to, List<Reason> reasons) {
        public Link {
            reasons = List.copyOf(reasons);
        }
    }

    private static final Set<EntityKind> TYPES = EnumSet.of(EntityKind.CLASS, EntityKind.INTERFACE,
            EntityKind.ENUM, EntityKind.RECORD, EntityKind.ANNOTATION);
    private static final Set<RelationshipKind> TYPE_USES = EnumSet.of(RelationshipKind.REFERENCES,
            RelationshipKind.INHERITS, RelationshipKind.IMPLEMENTS, RelationshipKind.INSTANTIATES);

    private final Map<String, List<Link>> uses = new TreeMap<>();
    private final Map<String, List<Link>> usedBy = new TreeMap<>();

    private final PythonNames python;
    private final List<Proof> proofs;

    private FileLinks(Finder finder) {
        this.python = finder.python;
        this.proofs = List.copyOf(finder.proofs);
        finder.found.forEach((from, targets) -> targets.forEach((to, reasons) -> {
            Link link = new Link(from, to, List.copyOf(reasons));
            uses.computeIfAbsent(from, k -> new ArrayList<>()).add(link);
            usedBy.computeIfAbsent(to, k -> new ArrayList<>()).add(link);
        }));
    }

    /** The files that this file uses, by path. */
    public List<Link> uses(String file) {
        return List.copyOf(uses.getOrDefault(file, List.of()));
    }

    /** The files that use this file, by path. */
    public List<Link> usedBy(String file) {
        return List.copyOf(usedBy.getOrDefault(file, List.of()));
    }

    public List<Link> all() {
        return uses.values().stream().flatMap(Collection::stream).toList();
    }

    /**
     * One recorded name for which only one declaration is possible. {@link NameUses} shows these.
     * They include names inside one file, which are not links between files.
     */
    record Proof(Relationship use, String targetId) {
    }

    List<Proof> proofs() {
        return proofs;
    }

    PythonNames python() {
        return python;
    }

    static FileLinks of(SoftwareModel model) {
        Finder finder = new Finder(model);
        finder.find();
        return new FileLinks(finder);
    }

    /** Collects the links. It holds large maps, so it lives only until the links are known. */
    private static final class Finder {

        private final SoftwareModel model;
        private final PythonNames python;
        private final List<Proof> proofs = new ArrayList<>();
        private final Map<String, Map<String, Set<Reason>>> found = new TreeMap<>();
        /** For each entity directly inside a file, the files that declare it. */
        private final Map<String, Set<String>> declaringFiles = new HashMap<>();

        Finder(SoftwareModel model) {
            this.model = model;
            this.python = new PythonNames(model);
        }

        void find() {
            List<Relationship> all = model.relationships();
            for (Relationship r : all) {
                if (r.kind() == RelationshipKind.CONTAINS && r.fromId().startsWith("file:")) {
                    declaringFiles.computeIfAbsent(r.toId(), k -> new TreeSet<>()).add(path(r.fromId()));
                }
            }
            List<Relationship> imports = all.stream()
                    .filter(r -> r.kind() == RelationshipKind.IMPORTS && !r.resolved())
                    .filter(r -> r.fromId().startsWith("file:")).toList();
            python(imports, all);
            java(imports, all);
            ada(imports);
        }

        private void add(String from, String to, Kind kind, String name, int line) {
            if (!from.equals(to)) {
                found.computeIfAbsent(from, k -> new TreeMap<>())
                        .computeIfAbsent(to, k -> new TreeSet<>(Comparator.comparingInt(Reason::line)
                                .thenComparing(Reason::kind).thenComparing(Reason::name)))
                        .add(new Reason(kind, name, line));
            }
        }

        private static String path(String fileId) {
            return fileId.substring("file:".length());
        }

        private Set<String> files(String language) {
            Set<String> out = new HashSet<>();
            for (Entity e : model.entitiesOfKind(EntityKind.FILE)) {
                if (e.language().equals(language)) {
                    out.add(path(e.id()));
                }
            }
            return out;
        }

        private static String recordedName(Relationship r) {
            return r.attributes().getOrDefault(EvidenceKeys.TYPE_NAME, r.toId());
        }

        private static int line(Relationship r) {
            return r.location().map(SourceLocation::startLine).orElse(0);
        }

        private static String beforeLast(String name, char separator) {
            return name.substring(0, Math.max(0, name.lastIndexOf(separator)));
        }

        // ---- Python ----

        private void python(List<Relationship> imports, List<Relationship> all) {
            for (Relationship r : imports) {
                String from = path(r.fromId());
                if (python.hasFile(from)) {
                    String target = python.importedFile(recordedName(r), from);
                    if (target != null) {
                        add(from, target, Kind.IMPORT, recordedName(r), line(r));
                    }
                    prove(r, python.find(recordedName(r), from));
                }
            }
            for (Relationship r : all) {
                String names = r.attributes().get(EvidenceKeys.NAMES_IN_FILE);
                if (names != null && r.fromId().startsWith("file:")) {
                    names.lines().forEach(use -> namesInFile(path(r.fromId()), use.split("\t")));
                }
                String name = r.resolved() ? null : r.attributes().get(EvidenceKeys.ABSOLUTE_NAME);
                if (name != null && r.location().isPresent()) {
                    prove(r, python.find(name, r.location().get().filePath()));
                }
            }
        }

        /** @param use form, user, full name and lines, see {@link EvidenceKeys#NAMES_IN_FILE} */
        private void namesInFile(String file, String[] use) {
            Entity target = use.length != 4 ? null : python.find(use[2], file);
            if (target == null || target.kind() == EntityKind.NAMESPACE) {
                return;
            }
            for (String line : use[3].split(",")) {
                int at = Integer.parseInt(line);
                prove(Relationship.builder(use[0].equals("subclass") ? RelationshipKind.INHERITS
                                : RelationshipKind.REFERENCES, use[1], target.id()).resolved(false)
                        .location(SourceLocation.of(file, at, at)).attribute(EvidenceKeys.ABSOLUTE_NAME, use[2])
                        .attribute(EvidenceKeys.NAMES_IN_FILE, use[0]).build(), target);
            }
        }

        private void prove(Relationship use, Entity target) {
            if (target != null) {
                proofs.add(new Proof(use, target.id()));
            }
        }

        // ---- Java ----

        private void java(List<Relationship> imports, List<Relationship> all) {
            Set<String> files = files("java");
            if (files.isEmpty()) {
                return;
            }
            Map<String, String> fileOfType = new HashMap<>();
            Map<String, Entity> types = new HashMap<>();
            Map<String, String> packageOfFile = new HashMap<>();
            Set<String> nestedNames = new HashSet<>();
            Set<String> declaredTwice = new HashSet<>();
            for (Entity e : model.entities()) {
                if (!e.language().equals("java") || !TYPES.contains(e.kind()) || e.location().isEmpty()) {
                    continue;
                }
                String file = e.location().get().filePath();
                Set<String> declaring = declaringFiles.get(e.id());
                fileOfType.put(e.qualifiedName(), file);
                types.put(e.qualifiedName(), e);
                if (declaring == null) {
                    nestedNames.add(e.name());
                } else if (declaring.size() > 1) {
                    declaredTwice.add(e.qualifiedName());
                } else {
                    packageOfFile.put(file, beforeLast(e.qualifiedName(), '.'));
                }
            }
            fileOfType.keySet().removeIf(name -> isInside(name, declaredTwice));
            types.keySet().retainAll(fileOfType.keySet());

            Map<String, Set<String>> importedAs = new HashMap<>();
            Map<String, Set<String>> importedNames = new HashMap<>();
            for (Relationship r : imports) {
                String from = path(r.fromId());
                if (!files.contains(from)) {
                    continue;
                }
                String name = recordedName(r);
                importedNames.computeIfAbsent(from, k -> new HashSet<>()).add(name.substring(name.lastIndexOf('.') + 1));
                // The second form is a static import: the type and then the name of a member.
                String target = fileOfType.getOrDefault(name, fileOfType.get(beforeLast(name, '.')));
                if (target != null) {
                    add(from, target, Kind.IMPORT, name, 0);
                    prove(r, types.getOrDefault(name, types.get(beforeLast(name, '.'))));
                }
                importedAs.computeIfAbsent(from + ":" + name.substring(name.lastIndexOf('.') + 1),
                        k -> new HashSet<>()).add(name);
            }
            for (Relationship r : all) {
                Entity user = r.resolved() || !TYPE_USES.contains(r.kind()) ? null : model.entity(r.fromId()).orElse(null);
                if (user == null || !user.language().equals("java") || user.location().isEmpty()
                        || isInside(user.qualifiedName(), declaredTwice)) {
                    continue;
                }
                String from = user.location().get().filePath();
                String name = recordedName(r).split("\\.", 2)[0];
                String home = packageOfFile.getOrDefault(from, "");
                Set<String> imported = importedAs.getOrDefault(from + ":" + name, Set.of());
                if (imported.size() == 1 && !nestedNames.contains(name) && recordedName(r).equals(name)) {
                    prove(r, types.get(imported.iterator().next()));
                }
                // A type variable has one letter by convention. An import or a nested type hides the package.
                if (home.isEmpty() || name.length() < 2 || nestedNames.contains(name)
                        || importedNames.getOrDefault(from, Set.of()).contains(name)) {
                    continue;
                }
                String target = fileOfType.get(home + "." + name);
                if (target != null) {
                    add(from, target, Kind.SAME_PACKAGE, name, 0);
                    if (recordedName(r).equals(name)) {
                        prove(r, types.get(home + "." + name));
                    }
                }
            }
        }

        /** Whether a name is one of the types, or a member of one. */
        private static boolean isInside(String name, Set<String> types) {
            return types.stream().anyMatch(t -> name.startsWith(t)
                    && (name.length() == t.length() || ".#".indexOf(name.charAt(t.length())) >= 0));
        }

        // ---- Ada ----

        private void ada(List<Relationship> imports) {
            Set<String> files = files("ada");
            if (files.isEmpty()) {
                return;
            }
            Map<String, Integer> firstDeclaration = new HashMap<>();
            Map<String, Set<String>> packages = new HashMap<>();
            Map<String, Set<String>> subprograms = new HashMap<>();
            Map<String, Entity> unitOfFile = new HashMap<>();
            for (Entity e : model.entities()) {
                if (!e.language().equals("ada") || e.kind() == EntityKind.FILE) {
                    continue;
                }
                e.location().ifPresent(l -> firstDeclaration.merge(l.filePath(), l.startLine(), Math::min));
                for (String part : List.of(Entity.Attributes.SPEC_LOCATION, Entity.Attributes.BODY_LOCATION)) {
                    e.attribute(part).ifPresent(at -> {
                        int colon = at.lastIndexOf(':');
                        firstDeclaration.merge(at.substring(0, colon), Integer.parseInt(at.substring(colon + 1)), Math::min);
                    });
                }
                Set<String> declaring = declaringFiles.getOrDefault(e.id(), Set.of());
                String unitName = e.qualifiedName().toLowerCase(Locale.ROOT).replaceFirst("\\(.*", "");
                if (e.kind() == EntityKind.PACKAGE || declaring.stream().anyMatch(f -> isFileOf(f, unitName))) {
                    declaring.forEach(f -> unitOfFile.merge(f + ":" + unitName, e, (x, y) -> x.kind() == EntityKind.PACKAGE ? x : y));
                }
                if (e.kind() == EntityKind.PACKAGE) {
                    addAll(packages, e.qualifiedName(), declaring);
                } else if (e.kind() == EntityKind.PROCEDURE || e.kind() == EntityKind.FUNCTION) {
                    // A subprogram inside another unit is no library unit. The file name must agree.
                    addAll(subprograms, unitName, declaring.stream().filter(f -> isFileOf(f, unitName)).toList());
                }
            }
            for (Relationship r : imports) {
                String from = path(r.fromId());
                // After the first declaration, "with Name;" is an aspect and not a context clause.
                if (!files.contains(from) || line(r) >= firstDeclaration.getOrDefault(from, Integer.MAX_VALUE)) {
                    continue;
                }
                String key = recordedName(r).toLowerCase(Locale.ROOT);
                Set<String> units = packages.getOrDefault(key, Set.of());
                Set<String> others = subprograms.getOrDefault(key, Set.of());
                String target = !units.isEmpty() && others.isEmpty() ? only(units, ".ads")
                        : units.isEmpty() && others.stream().anyMatch(f -> f.endsWith(".ads")) ? only(others, ".ads")
                        : units.isEmpty() ? only(others, ".adb") : null;
                if (target != null) {
                    add(from, target, Kind.IMPORT, recordedName(r), line(r));
                    prove(r, unitOfFile.get(target + ":" + key));
                }
            }
            for (Entity e : model.entitiesOfKind(EntityKind.PACKAGE)) {
                String spec = only(packages.getOrDefault(e.qualifiedName().toLowerCase(Locale.ROOT), Set.of()), ".ads");
                if (spec != null && e.language().equals("ada")) {
                    declaringFiles.getOrDefault(e.id(), Set.of()).stream().filter(f -> f.endsWith(".adb"))
                            .forEach(body -> add(body, spec, Kind.SPECIFICATION, e.qualifiedName(), 0));
                }
            }
        }

        private static void addAll(Map<String, Set<String>> units, String name, Collection<String> files) {
            if (!files.isEmpty()) {
                units.computeIfAbsent(name.toLowerCase(Locale.ROOT), k -> new TreeSet<>()).addAll(files);
            }
        }

        /** The usual file of {@code Parent.Child} is {@code parent-child.adb}. */
        private static boolean isFileOf(String file, String unitName) {
            return baseName(file).equalsIgnoreCase(unitName.replace('.', '-'));
        }

        private static String baseName(String file) {
            return beforeLast(file.substring(file.lastIndexOf('/') + 1), '.');
        }

        /** The only file with this ending, or null when there is none or more than one. */
        private static String only(Set<String> files, String ending) {
            List<String> matches = files.stream().filter(f -> f.endsWith(ending)).toList();
            return matches.size() == 1 ? matches.get(0) : null;
        }
    }
}
