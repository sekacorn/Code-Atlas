package com.codeatlas.onboarding;

import com.codeatlas.model.EntityKind;
import com.codeatlas.tools.AtlasToolApi;
import com.codeatlas.tools.FileRole;
import com.codeatlas.tools.Views;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Finds the front doors: the files that people who use a package meet first. The files that
 * most source files import are often not the ones that a user calls.
 *
 * <p>Tests, examples and docs show how a package is used. A source file is a front door when
 * one of them uses it in one of these ways:
 * <ul>
 *   <li>through a public package file, which passes on a name that the file defines;</li>
 *   <li>directly, as in {@code from package.module import Name}, when the module is public.</li>
 * </ul>
 * A file or folder that starts with "_" is private, unless a public package file passes on its
 * names. A file that mostly defines exceptions is not a front door.
 *
 * <p>The score is {@code sqrt(files that use it / most files that use one door)
 * + sqrt(public names, at most 16 / 16)/4}. A name that a package file offers is a stronger
 * promise than a module that a test imports, so those files come first.
 *
 * <p>Calls are matched by name, because Python code does not say which object a call belongs to.
 */
final class PythonFrontDoors {

    private static final String PACKAGE_FILE = "/__init__.py";
    /** More public names than this do not make a file more important. */
    private static final int MANY_NAMES = 16;
    /** Sub-packages of a large framework that give one file each. */
    private static final int MAX_PACKAGES = 6;

    /** A name that a source file defines. */
    private record Name(String file, String name) {
    }

    /** @param usedBy the evidence, for example "used by 52 test and example files" */
    record Door(String file, String usedBy) {
    }

    private final PythonRanking ranking;
    private final PythonCode code;
    private final String topPackage;
    private final List<String> publicPackages;
    private final Map<String, Set<String>> declared = new HashMap<>();
    private final Map<Name, Optional<Name>> definitions = new HashMap<>();

    /** The public names of each file that users can reach, and the files that use them. */
    private final Map<String, Set<String>> publicNames = new HashMap<>();
    private final Map<String, Set<String>> users = new HashMap<>();
    /** Files with a name that a public package file passes on. */
    private final Set<String> offered = new TreeSet<>();
    /** For each package, the users of each file: through the package file, and with a direct import. */
    private final Map<String, Map<String, Set<String>>> throughPackage = new TreeMap<>();
    private final Map<String, Map<String, Set<String>>> direct = new TreeMap<>();
    private final Set<String> offeringPackages = new TreeSet<>();
    private final Set<String> exceptionFiles;

    PythonFrontDoors(AtlasToolApi api, PythonCode code, PythonRanking ranking) {
        this.ranking = ranking;
        this.code = code;
        this.topPackage = ranking.packageFile().orElse("");
        this.publicPackages = code.files(role -> role == FileRole.SOURCE).stream()
                .filter(f -> f.endsWith(PACKAGE_FILE) && !isPrivate(f)).toList();
        for (EntityKind kind : List.of(EntityKind.CLASS, EntityKind.FUNCTION)) {
            for (Views.EntityView e : PythonCode.search(api, kind)) {
                String file = OnboardingText.fileOf(e);
                if (file.endsWith(".py") && e.qualifiedName().equals(PythonCode.moduleName(file) + "." + e.name())) {
                    declared.computeIfAbsent(file, k -> new TreeSet<>()).add(e.name());
                }
            }
        }
        List<Views.NameUse> baseClasses = api.getNameUses("INHERITS", "python", Integer.MAX_VALUE).value();
        this.exceptionFiles = exceptionFiles(PythonCode.search(api, EntityKind.CLASS), baseClasses);
        publicPackages.forEach(this::readOffer);
        readUsers(namesByFile(api, baseClasses));
    }

    /** Names that each file calls or extends. A base class such as {@code click.Group} keeps its first part. */
    private static Map<String, Set<String>> namesByFile(AtlasToolApi api, List<Views.NameUse> baseClasses) {
        Map<String, Set<String>> names = new HashMap<>();
        for (Views.NameUse call : api.getNameUses("CALLS", "python", Integer.MAX_VALUE).value()) {
            names.computeIfAbsent(call.file(), k -> new TreeSet<>()).add(call.name());
        }
        baseClasses.stream().filter(b -> b.name().contains("."))
                .forEach(b -> names.computeIfAbsent(b.file(), k -> new TreeSet<>()).add(b.name()));
        return names;
    }

    // ---- what the package files offer ----

    private void readOffer(String packageFile) {
        Set<Name> names = new LinkedHashSet<>();
        for (Views.ImportView i : code.imports(packageFile)) {
            boolean wholeModule = ranking.fileFor(i.importedName()).filter(f -> isModule(i.importedName(), f)).isPresent();
            if (!wholeModule) {
                definition(i.importedName(), true).ifPresent(names::add);
            }
        }
        declared.getOrDefault(packageFile, Set.of()).forEach(n -> names.add(new Name(packageFile, n)));
        for (Name n : names) {
            if (belongsTo(packageFile, n)) {
                offeringPackages.add(packageFile);
                offer(n);
            }
        }
    }

    private void offer(Name n) {
        offered.add(n.file());
        publicNames.computeIfAbsent(n.file(), k -> new TreeSet<>()).add(n.name());
    }

    /** A package offers only the names that its own folder defines, not those of another package. */
    private static boolean belongsTo(String packageFile, Name n) {
        return !n.name().startsWith("_") && n.file().startsWith(folder(packageFile));
    }

    /** The class, function or variable that an imported name means, also when package files pass it on. */
    private Optional<Name> definition(String importedName, boolean orVariable) {
        Name key = new Name(orVariable ? "variable" : "", importedName);
        if (!definitions.containsKey(key)) {
            definitions.put(key, definition(importedName, orVariable, new TreeSet<>()));
        }
        return definitions.get(key);
    }

    private Optional<Name> definition(String importedName, boolean orVariable, Set<String> seen) {
        String file = ranking.fileFor(importedName).orElse("");
        if (FileRole.of(file) != FileRole.SOURCE || file.isEmpty() || !seen.add(importedName)) {
            return Optional.empty();
        }
        String module = PythonCode.moduleName(file);
        String prefix = (importedName.startsWith(module + ".") ? module : PythonCode.importName(file)) + ".";
        String name = importedName.startsWith(prefix) ? importedName.substring(prefix.length()) : "";
        if (name.isEmpty() || name.contains(".")) {
            return Optional.empty();
        }
        if (declared.getOrDefault(file, Set.of()).contains(name)) {
            return Optional.of(new Name(file, name));
        }
        Set<Name> passedOn = new LinkedHashSet<>();
        Set<Name> fromStar = new LinkedHashSet<>();
        for (Views.ImportView i : code.imports(file)) {
            if (last(i.importedName()).equals(name) && !i.importedName().equals(importedName)) {
                definition(i.importedName(), orVariable, new TreeSet<>(seen)).ifPresent(passedOn::add);
            } else if (file.endsWith(PACKAGE_FILE) && !name.startsWith("_")) {
                // The parser records "from .x import *" as an import of the module x.
                ranking.fileFor(i.importedName()).filter(f -> !f.equals(file) && f.startsWith(folder(file)))
                        .filter(f -> isModule(i.importedName(), f) && declared.getOrDefault(f, Set.of()).contains(name))
                        .ifPresent(f -> fromStar.add(new Name(f, name)));
            }
        }
        Set<Name> found = passedOn.isEmpty() ? fromStar : passedOn;
        if (found.isEmpty() && orVariable && !file.endsWith(PACKAGE_FILE)) {
            return Optional.of(new Name(file, name));
        }
        return found.size() == 1 ? Optional.of(found.iterator().next()) : Optional.empty();
    }

    // ---- who uses them ----

    private void readUsers(Map<String, Set<String>> namesOf) {
        for (String user : code.files(role -> role == FileRole.TEST || role == FileRole.EXAMPLE || role == FileRole.DOCS)) {
            for (Views.ImportView i : code.imports(user)) {
                String file = ranking.fileFor(i.importedName()).orElse("");
                if (FileRole.of(file) != FileRole.SOURCE || file.isEmpty()) {
                    continue;
                }
                if (publicPackages.contains(file)) {
                    readPackageImport(user, file, i.importedName(), namesOf.getOrDefault(user, Set.of()));
                } else if (!file.endsWith(PACKAGE_FILE) && !isPrivate(file)) {
                    readModuleImport(user, file, i.importedName());
                }
            }
        }
    }

    private void readPackageImport(String user, String packageFile, String importedName, Set<String> namesOfUser) {
        List<Name> used = new ArrayList<>();
        if (isModule(importedName, packageFile)) {
            String alias = last(importedName) + ".";
            for (String n : namesOfUser) {
                String name = n.contains(".") ? n.endsWith(alias + last(n)) ? last(n) : "" : n;
                if (!name.isEmpty()) {
                    definition(importedName + "." + name, false).ifPresent(used::add);
                }
            }
        } else {
            definition(importedName, true).ifPresent(used::add);
        }
        for (Name n : used) {
            if (belongsTo(packageFile, n)) {
                offeringPackages.add(packageFile);
                offer(n);
                add(throughPackage, packageFile, n.file(), user);
            }
        }
    }

    private void readModuleImport(String user, String file, String importedName) {
        if (!isModule(importedName, file)) {
            Name defined = definition(importedName, true).orElse(null);
            if (defined == null || !defined.file().equals(file) || defined.name().startsWith("_")) {
                return;
            }
            publicNames.computeIfAbsent(file, k -> new TreeSet<>()).add(defined.name());
        }
        String home = publicPackages.stream().filter(p -> file.startsWith(folder(p)))
                .max(Comparator.comparingInt(String::length)).orElse(topPackage);
        add(direct, home, file, user);
    }

    private void add(Map<String, Map<String, Set<String>>> uses, String packageFile, String file, String user) {
        uses.computeIfAbsent(packageFile, k -> new TreeMap<>()).computeIfAbsent(file, k -> new TreeSet<>()).add(user);
        users.computeIfAbsent(file, k -> new TreeSet<>()).add(user);
    }

    // ---- the result ----

    /** All front doors, the best first. */
    List<Door> ranked() {
        int most = Math.max(1, candidates().stream().mapToInt(f -> users.get(f).size()).max().orElse(1));
        return candidates().stream()
                .sorted(Comparator.comparing((String f) -> !offered.contains(f))
                        .thenComparingDouble(f -> -score(f, most)).thenComparing(Comparator.naturalOrder()))
                .map(this::door).toList();
    }

    private List<String> candidates() {
        return users.keySet().stream().filter(f -> !f.equals(topPackage) && !exceptionFiles.contains(f))
                .filter(f -> !isPrivate(f) || offered.contains(f)).toList();
    }

    private double score(String file, int most) {
        int names = Math.min(publicNames.getOrDefault(file, Set.of()).size(), MANY_NAMES);
        return Math.sqrt(users.get(file).size() / (double) most) + Math.sqrt(names / (double) MANY_NAMES) / 4;
    }

    /**
     * Whether most users do not use the files of the top folder. A large framework is such a
     * project: its users import {@code framework.forms}, not {@code framework}.
     */
    boolean usersMeetSubPackages() {
        Set<String> all = new TreeSet<>();
        users.values().forEach(all::addAll);
        Set<String> atTheTop = new TreeSet<>(usersOf(throughPackage.get(topPackage)));
        atTheTop.addAll(usersOf(direct.get(topPackage)));
        return 2 * atTheTop.size() < all.size();
    }

    /** The most used file of each of the most used sub-packages. Packages that offer names come first. */
    List<Door> bestOfEachPackage(Set<String> notThese) {
        Map<String, Map<String, Set<String>>> uses = new TreeMap<>();
        direct.forEach((p, files) -> {
            if (!offeringPackages.contains(p)) {
                uses.put(p, files);
            }
        });
        uses.putAll(throughPackage);
        List<String> order = uses.keySet().stream().filter(p -> !p.equals(topPackage))
                .sorted(Comparator.comparing((String p) -> !offeringPackages.contains(p))
                        .thenComparingInt(p -> -usersOf(uses.get(p)).size()).thenComparing(Comparator.naturalOrder()))
                .toList();
        Set<String> candidates = new TreeSet<>(candidates());
        candidates.removeAll(notThese);
        List<String> chosen = new ArrayList<>();
        List<Door> out = new ArrayList<>();
        for (String p : order) {
            // A package and a package inside it are one subject.
            boolean known = chosen.stream().anyMatch(c -> folder(c).startsWith(folder(p)) || folder(p).startsWith(folder(c)));
            Optional<String> best = known || out.size() == MAX_PACKAGES ? Optional.empty()
                    : uses.get(p).keySet().stream().filter(candidates::contains)
                    .min(Comparator.comparingInt((String f) -> -uses.get(p).get(f).size())
                            .thenComparing(Comparator.naturalOrder()));
            best.ifPresent(f -> {
                chosen.add(p);
                candidates.remove(f);
                out.add(door(f));
            });
        }
        return out;
    }

    private static Set<String> usersOf(Map<String, Set<String>> files) {
        return files == null ? Set.of() : files.values().stream().flatMap(Collection::stream)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private Door door(String file) {
        Set<String> by = users.get(file);
        Set<FileRole> roles = by.stream().map(FileRole::of).collect(Collectors.toCollection(TreeSet::new));
        List<String> kinds = new ArrayList<>();
        if (roles.contains(FileRole.TEST)) {
            kinds.add("test");
        }
        if (roles.contains(FileRole.EXAMPLE)) {
            kinds.add("example");
        }
        if (roles.contains(FileRole.DOCS)) {
            kinds.add("docs");
        }
        String kind = kinds.size() < 2 ? String.join("", kinds)
                : String.join(", ", kinds.subList(0, kinds.size() - 1)) + " and " + kinds.get(kinds.size() - 1);
        return new Door(file, "used by " + by.size() + " " + kind + (by.size() == 1 ? " file" : " files"));
    }

    // ---- helpers ----

    /** Files whose public names are mostly exceptions: users meet them only when something fails. */
    private Set<String> exceptionFiles(List<Views.EntityView> classes, List<Views.NameUse> baseClasses) {
        Map<String, Set<String>> basesOf = new HashMap<>();
        baseClasses.forEach(b -> basesOf.computeIfAbsent(b.fromId(), k -> new TreeSet<>()).add(last(b.name())));
        Map<String, Integer> exceptions = new HashMap<>();
        for (Views.EntityView c : classes) {
            String file = OnboardingText.fileOf(c);
            if (declared.getOrDefault(file, Set.of()).contains(c.name()) && !c.name().startsWith("_")
                    && isException(c.stableId(), c.name(), basesOf, new TreeSet<>())) {
                exceptions.merge(file, 1, Integer::sum);
            }
        }
        return exceptions.keySet().stream().filter(f -> 2L * exceptions.get(f)
                > declared.get(f).stream().filter(n -> !n.startsWith("_")).count()).collect(Collectors.toSet());
    }

    /** Whether a class extends an exception, also through other classes of the same file. */
    private static boolean isException(String id, String name, Map<String, Set<String>> basesOf, Set<String> seen) {
        if (!seen.add(id)) {
            return false;
        }
        String file = id.substring(0, id.length() - name.length());
        return basesOf.getOrDefault(id, Set.of()).stream().anyMatch(b -> b.endsWith("Error") || b.endsWith("Exception")
                || b.endsWith("Warning") || isException(file + b, b, basesOf, seen));
    }

    /** A name such as {@code __init__} is not private. */
    private static boolean isPrivate(String file) {
        return Arrays.stream(file.split("/")).anyMatch(p -> p.startsWith("_") && !p.startsWith("__"));
    }

    private static boolean isModule(String importedName, String file) {
        return importedName.equals(PythonCode.moduleName(file)) || importedName.equals(PythonCode.importName(file));
    }

    private static String last(String dottedName) {
        return dottedName.substring(dottedName.lastIndexOf('.') + 1);
    }

    private static String folder(String packageFile) {
        return packageFile.substring(0, packageFile.lastIndexOf('/') + 1);
    }
}
