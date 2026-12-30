package com.codeatlas.tools;

import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.EvidenceKeys;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.model.SoftwareModel;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Python names as the code writes them. The index names a class by its path, such as
 * {@code src.click.core.Option}. Python code uses {@code click.core.Option}, and also
 * {@code click.Option}, because the package passes the class on. This class connects the forms.
 * When a name can mean more than one thing, it finds nothing.
 */
final class PythonNames {

    private static final String PACKAGE_FILE = "__init__.py";
    /** Packages can pass a name on from one to the next. A longer chain is probably a circle. */
    private static final int MOST_STEPS = 10;
    private static final Set<EntityKind> DECLARED = Set.of(EntityKind.CLASS, EntityKind.FUNCTION, EntityKind.METHOD,
            EntityKind.NAMESPACE);

    /** A module and the folder that its name starts from: "" for the repository, or a {@code src} folder. */
    private record Module(String file, String root) {
    }

    /** One name that a module takes from another place and passes on. */
    record PassedOn(String file, String localName, String target, int line) {
    }

    private final Set<String> files = new HashSet<>();
    private final Map<String, Set<Module>> modules = new HashMap<>();
    private final Map<String, Entity> declared = new HashMap<>();
    /** For each file, the names that it passes on. */
    private final Map<String, Map<String, PassedOn>> passedOn = new HashMap<>();
    /** The start of a stored name that no import has, such as "src.". The longest comes first. */
    private final Set<String> sourceFolders = new TreeSet<>(
            Comparator.comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder()));

    PythonNames(SoftwareModel model) {
        for (Entity e : model.entities()) {
            if (e.language().equals("python")) {
                if (e.kind() == EntityKind.FILE) {
                    files.add(e.qualifiedName());
                } else if (DECLARED.contains(e.kind())) {
                    // A function with the name of a module hides it, see isHidden.
                    declared.merge(e.qualifiedName(), e, (a, b) -> a.kind() == EntityKind.NAMESPACE ? b : a);
                }
            }
        }
        for (String file : files) {
            if (!file.endsWith(".py")) {
                continue;
            }
            addModule(file, "");
            int src = ("/" + file).lastIndexOf("/src/");
            if (src >= 0) {
                String root = file.substring(0, src + "src/".length());
                addModule(file, root);
                if (!files.contains(root + PACKAGE_FILE)) {
                    sourceFolders.add(root.replace('/', '.'));
                }
            }
        }
        for (Relationship r : model.relationships()) {
            String local = r.attributes().get(EvidenceKeys.LOCAL_NAME);
            if (local != null && r.kind() == RelationshipKind.IMPORTS && !r.resolved()) {
                String file = r.fromId().substring("file:".length());
                passedOn.computeIfAbsent(file, k -> new HashMap<>()).put(local, new PassedOn(file, local,
                        r.attributes().getOrDefault(EvidenceKeys.TYPE_NAME, r.toId()),
                        r.location().map(l -> l.startLine()).orElse(0)));
            }
        }
    }

    /** In an import, a point separates folders. So no import can reach "os.path.py" or a file in "a.b/". */
    private void addModule(String file, String root) {
        if (file.indexOf('.', root.length()) == file.length() - ".py".length()) {
            modules.computeIfAbsent(moduleName(file, root), k -> new HashSet<>()).add(new Module(file, root));
        }
    }

    boolean hasFile(String file) {
        return files.contains(file);
    }

    List<PassedOn> passedOn() {
        return passedOn.values().stream().flatMap(m -> m.values().stream())
                .sorted(Comparator.comparing(PassedOn::file).thenComparing(PassedOn::localName)).toList();
    }

    /** The name without the source folder: {@code click.core.Option} for {@code src.click.core.Option}. */
    String shown(String name) {
        for (String folder : sourceFolders) {
            if (name.startsWith(folder) && name.length() > folder.length()) {
                return name.substring(folder.length());
            }
        }
        return name;
    }

    /** Whether a file makes names of other files available to its users. Any other file only uses them. */
    static boolean isPackage(String file) {
        return file.equals(PACKAGE_FILE) || file.endsWith("/" + PACKAGE_FILE);
    }

    /** The name by which other code reaches something in a file, such as {@code click.Option}. */
    String shownIn(String file, String localName) {
        return shown(moduleName(file, "") + "." + localName);
    }

    private static String moduleName(String file, String root) {
        String path = file.substring(root.length(), file.length() - ".py".length());
        String name = path.equals("__init__") ? "" : path.endsWith("/__init__")
                ? path.substring(0, path.length() - "/__init__".length()) : path;
        return name.replace('/', '.');
    }

    /** An import names a module or one name inside it, so at most one part of the name is not a file. */
    String importedFile(String name, String from) {
        for (String module : List.of(name, beforeLast(name))) {
            List<Module> reachable = reachable(module, from);
            if (!reachable.isEmpty()) {
                String file = certainFile(reachable, module, from);
                // "from pkg import process" gives what the package itself calls "process", if there is something.
                boolean hidden = file != null && module.equals(name) && isHidden(file);
                return hidden ? certainFile(reachable(beforeLast(name), from), beforeLast(name), from) : file;
            }
        }
        return null;
    }

    private List<Module> reachable(String module, String from) {
        Set<Module> all = module.isEmpty() ? Set.of() : modules.getOrDefault(module, Set.of());
        return all.stream().filter(m -> m.root().isEmpty() || from.startsWith(beforeSource(m.root()))).toList();
    }

    private String certainFile(List<Module> reachable, String module, String from) {
        return reachable.size() == 1 && isCertain(reachable.get(0), module, from) ? reachable.get(0).file() : null;
    }

    /** Whether no part of the name is a module of this repository, so the name comes from a library. */
    boolean isOutside(String name, String from) {
        for (String module = name; !module.isEmpty(); module = beforeLast(module)) {
            if (!reachable(module, from).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    /**
     * What a full name stands for in a file: a module, a class, a function or a method.
     *
     * @return null when nothing in this repository has the name, or when that is not certain
     */
    Entity find(String name, String from) {
        return find(name, from, 0);
    }

    private Entity find(String name, String from, int steps) {
        for (String module = name; !module.isEmpty() && steps < MOST_STEPS; module = beforeLast(module)) {
            List<Module> reachable = reachable(module, from);
            if (reachable.isEmpty()) {
                continue;
            }
            String file = certainFile(reachable, module, from);
            if (file == null || isHidden(file)) {
                return null;
            }
            String stored = moduleName(file, "");
            if (module.length() == name.length()) {
                return declared.get(stored);
            }
            String inside = name.substring(module.length() + 1);
            String first = inside.contains(".") ? inside.substring(0, inside.indexOf('.')) : inside;
            PassedOn next = passedOn.getOrDefault(file, Map.of()).get(first);
            Entity here = declared.get(stored + "." + first);
            if (next != null) {
                return here != null ? null : find(next.target() + inside.substring(first.length()), file, steps + 1);
            }
            // A member that is not in the class itself can come from a base class. The class is still used.
            return here == null || here.kind() == EntityKind.NAMESPACE ? null
                    : declared.getOrDefault(stored + "." + inside, here);
        }
        return null;
    }

    /** Whether the package around a module gives the name of the module to something else. */
    private boolean isHidden(String file) {
        String module = moduleName(file, "");
        String folder = file.endsWith("/" + PACKAGE_FILE) ? parent(folder(file)) : folder(file);
        String name = module.substring(module.lastIndexOf('.') + 1);
        PassedOn other = passedOn.getOrDefault(folder + PACKAGE_FILE, Map.of()).get(name);
        Entity same = declared.get(module);
        return other != null && !other.target().equals(module) && !other.target().equals(shown(module))
                || same != null && same.kind() != EntityKind.NAMESPACE;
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
    private boolean isCertain(Module target, String module, String from) {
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

    private static String folder(String path) {
        return path.substring(0, path.lastIndexOf('/') + 1);
    }

    private static String parent(String folder) {
        return folder.isEmpty() ? "" : folder(folder.substring(0, folder.length() - 1));
    }

    private static String beforeLast(String name) {
        return name.substring(0, Math.max(0, name.lastIndexOf('.')));
    }
}
