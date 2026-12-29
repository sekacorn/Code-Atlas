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

    private FileLinks(Map<String, Map<String, Set<Reason>>> found) {
        found.forEach((from, targets) -> targets.forEach((to, reasons) -> {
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

    static FileLinks of(SoftwareModel model) {
        return new FileLinks(new Finder(model).find());
    }

    /** Collects the links. It holds large maps, so it lives only until the links are known. */
    private static final class Finder {

        private static final String PACKAGE_FILE = "__init__.py";

        private final SoftwareModel model;
        private final Map<String, Map<String, Set<Reason>>> found = new TreeMap<>();
        /** For each entity directly inside a file, the files that declare it. */
        private final Map<String, Set<String>> declaringFiles = new HashMap<>();

        Finder(SoftwareModel model) {
            this.model = model;
        }

        Map<String, Map<String, Set<Reason>>> find() {
            List<Relationship> all = model.relationships();
            for (Relationship r : all) {
                if (r.kind() == RelationshipKind.CONTAINS && r.fromId().startsWith("file:")) {
                    declaringFiles.computeIfAbsent(r.toId(), k -> new TreeSet<>()).add(path(r.fromId()));
                }
            }
            List<Relationship> imports = all.stream()
                    .filter(r -> r.kind() == RelationshipKind.IMPORTS && !r.resolved())
                    .filter(r -> r.fromId().startsWith("file:")).toList();
            python(imports);
            java(imports, all);
            ada(imports);
            return found;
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

        private static String folder(String path) {
            return path.substring(0, path.lastIndexOf('/') + 1);
        }

        private static String beforeLast(String name, char separator) {
            return name.substring(0, Math.max(0, name.lastIndexOf(separator)));
        }

        // ---- Python ----

        /** A module and the folder that its name starts from: "" for the repository, or a {@code src} folder. */
        private record Module(String file, String root) {
        }

        private void python(List<Relationship> imports) {
            Set<String> files = files("python");
            Map<String, Set<Module>> modules = new HashMap<>();
            for (String file : files) {
                if (!file.endsWith(".py")) {
                    continue;
                }
                modules.computeIfAbsent(moduleName(file, ""), k -> new HashSet<>()).add(new Module(file, ""));
                int src = ("/" + file).lastIndexOf("/src/");
                if (src >= 0) {
                    String root = file.substring(0, src + "src/".length());
                    modules.computeIfAbsent(moduleName(file, root), k -> new HashSet<>()).add(new Module(file, root));
                }
            }
            for (Relationship r : imports) {
                String from = path(r.fromId());
                if (files.contains(from)) {
                    String target = pythonFile(recordedName(r), from, modules, files);
                    if (target != null) {
                        add(from, target, Kind.IMPORT, recordedName(r), line(r));
                    }
                }
            }
        }

        private static String moduleName(String file, String root) {
            String path = file.substring(root.length(), file.length() - ".py".length());
            String name = path.equals("__init__") ? "" : path.endsWith("/__init__")
                    ? path.substring(0, path.length() - "/__init__".length()) : path;
            return name.replace('/', '.');
        }

        /** An import names a module or one name inside it, so at most one part of the name is not a file. */
        private static String pythonFile(String name, String from, Map<String, Set<Module>> modules,
                                         Set<String> files) {
            for (String module : List.of(name, beforeLast(name, '.'))) {
                Set<Module> all = module.isEmpty() ? Set.of() : modules.getOrDefault(module, Set.of());
                List<Module> reachable = all.stream()
                        .filter(m -> m.root().isEmpty() || from.startsWith(beforeSource(m.root()))).toList();
                if (!reachable.isEmpty()) {
                    return reachable.size() == 1 && isCertain(reachable.get(0), module, from, files)
                            ? reachable.get(0).file() : null;
                }
            }
            return null;
        }

        /** The project folder that contains a {@code src} folder: {@code lib/src/} is in {@code lib/}. */
        private static String beforeSource(String root) {
            return root.substring(0, root.length() - "src/".length());
        }

        /**
         * Either both files are in one regular package, or the first folder of the name is a regular
         * package. Python looks for everything below a regular package only in that package. In the
         * second case, a module next to the importing file can have the same first name, and then
         * Python can choose either one.
         */
        private static boolean isCertain(Module target, String module, String from, Set<String> files) {
            for (String folder = folder(target.file()); !folder.isEmpty(); folder = parent(folder)) {
                if (from.startsWith(folder) && files.contains(folder + PACKAGE_FILE)) {
                    return true;
                }
            }
            String root = target.root();
            int end = target.file().indexOf('/', root.length());
            boolean regular = end < 0 || files.contains(target.file().substring(0, end + 1) + PACKAGE_FILE);
            String near = folder(from) + (module.contains(".") ? module.substring(0, module.indexOf('.')) : module);
            boolean hidden = !folder(from).equals(root)
                    && (files.contains(near + ".py") || files.contains(near + "/" + PACKAGE_FILE));
            return regular && !hidden;
        }

        private static String parent(String folder) {
            return folder(folder.substring(0, folder.length() - 1));
        }

        // ---- Java ----

        private void java(List<Relationship> imports, List<Relationship> all) {
            Set<String> files = files("java");
            if (files.isEmpty()) {
                return;
            }
            Map<String, String> fileOfType = new HashMap<>();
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
                if (declaring == null) {
                    nestedNames.add(e.name());
                } else if (declaring.size() > 1) {
                    declaredTwice.add(e.qualifiedName());
                } else {
                    packageOfFile.put(file, beforeLast(e.qualifiedName(), '.'));
                }
            }
            fileOfType.keySet().removeIf(name -> isInside(name, declaredTwice));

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
                }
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
                // A type variable has one letter by convention. An import or a nested type hides the package.
                if (home.isEmpty() || name.length() < 2 || nestedNames.contains(name)
                        || importedNames.getOrDefault(from, Set.of()).contains(name)) {
                    continue;
                }
                String target = fileOfType.get(home + "." + name);
                if (target != null) {
                    add(from, target, Kind.SAME_PACKAGE, name, 0);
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
                if (e.kind() == EntityKind.PACKAGE) {
                    addAll(packages, e.qualifiedName(), declaring);
                } else if (e.kind() == EntityKind.PROCEDURE || e.kind() == EntityKind.FUNCTION) {
                    // The parser keeps only the first part of a name such as "Parent.Child", but
                    // the usual file name has all parts. So the file name must agree.
                    addAll(subprograms, e.name(), declaring.stream()
                            .filter(f -> baseName(f).equalsIgnoreCase(e.name())).toList());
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
