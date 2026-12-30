package com.codeatlas.onboarding;

import com.codeatlas.model.EntityKind;
import com.codeatlas.tools.AtlasToolApi;
import com.codeatlas.tools.FileRole;
import com.codeatlas.tools.Views;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * The Python files of one repository, by role and package. A repository can have several
 * thousand Python files, so this class reads all of them instead of the first
 * {@link OnboardingText#CANDIDATE_CAP}.
 */
final class PythonCode {

    private static final String PACKAGE_FILE = "/__init__.py";

    /** Paths relative to the repository root, sorted. */
    private final TreeSet<String> files = new TreeSet<>();
    /** For each file, every import with the full name that the parser recorded. */
    private final Map<String, List<Views.ImportView>> imports = new HashMap<>();

    private final boolean parsed;
    /** The files of each role. */
    private final Map<FileRole, List<String>> byRole = new EnumMap<>(FileRole.class);
    private final List<String> packages;

    PythonCode(AtlasToolApi api) {
        parsed = !search(api, EntityKind.NAMESPACE).isEmpty();
        search(api, EntityKind.FILE).forEach(f -> files.add(f.qualifiedName()));
        for (Views.ImportView i : api.getImports(null, Integer.MAX_VALUE).value()) {
            String file = i.fromId().substring("file:".length());
            if (files.contains(file)) {
                imports.computeIfAbsent(file, k -> new ArrayList<>()).add(i);
            }
        }
        files.forEach(f -> byRole.computeIfAbsent(FileRole.of(f), k -> new ArrayList<>()).add(f));
        packages = outermostPackages();
    }

    static List<Views.EntityView> search(AtlasToolApi api, EntityKind kind) {
        return api.searchEntities("", kind.name(), "python", Integer.MAX_VALUE).value();
    }

    /** False when this build of Code Atlas has no Python parser. */
    boolean parsed() {
        return parsed;
    }

    List<String> files(Predicate<FileRole> role) {
        return byRole.entrySet().stream().filter(e -> role.test(e.getKey())).flatMap(e -> e.getValue().stream())
                .sorted().toList();
    }

    List<Views.ImportView> imports(String file) {
        return imports.getOrDefault(file, List.of());
    }

    /** The {@code __init__.py} of each outermost source package, the largest package first. */
    List<String> packages() {
        return packages;
    }

    private List<String> outermostPackages() {
        Set<String> folders = new HashSet<>();
        for (String file : byRole.getOrDefault(FileRole.SOURCE, List.of())) {
            if (file.endsWith(PACKAGE_FILE)) {
                folders.add(folder(file));
            }
        }
        Map<String, Integer> sizes = new HashMap<>();
        return folders.stream().filter(f -> !isInside(f, folders)).map(f -> f + PACKAGE_FILE.substring(1))
                .sorted(Comparator.comparingInt((String f) -> sizes.computeIfAbsent(f, this::sourceFilesIn)).reversed()
                        .thenComparing(Comparator.naturalOrder()))
                .toList();
    }

    /** Whether one of the folders is around this one. */
    private static boolean isInside(String folder, Set<String> folders) {
        for (int slash = folder.indexOf('/'); slash < folder.length() - 1; slash = folder.indexOf('/', slash + 1)) {
            if (folders.contains(folder.substring(0, slash + 1))) {
                return true;
            }
        }
        return false;
    }

    int sourceFilesIn(String packageFile) {
        String folder = folder(packageFile);
        return (int) byRole.getOrDefault(FileRole.SOURCE, List.of()).stream().filter(f -> f.startsWith(folder)).count();
    }

    /** The dotted form of the whole path, as the parser writes it: {@code src/shop/db.py} is {@code src.shop.db}. */
    static String moduleName(String file) {
        String path = file.endsWith(PACKAGE_FILE) ? file.substring(0, file.length() - PACKAGE_FILE.length())
                : file.substring(0, file.length() - ".py".length());
        return path.replace('/', '.');
    }

    /** The name that an import uses: {@code src/shop/db.py} is {@code shop.db}. */
    static String importName(String file) {
        return withoutSourceRoot(moduleName(file));
    }

    /** The name that an import uses for a class, function or method: {@code shop.db.connect}. */
    static String importName(String qualifiedName, String file) {
        String module = file.endsWith(".py") ? moduleName(file) : "";
        return !module.isEmpty() && qualifiedName.startsWith(module + ".")
                ? importName(file) + qualifiedName.substring(module.length()) : qualifiedName;
    }

    /** {@code src.shop.db} is {@code shop.db}: a {@code src} folder is not part of the name. */
    static String withoutSourceRoot(String dottedName) {
        String name = "." + dottedName;
        int src = name.lastIndexOf(".src.");
        return name.substring(src < 0 ? 1 : src + ".src.".length());
    }

    private static String folder(String packageFile) {
        return packageFile.substring(0, packageFile.lastIndexOf('/') + 1);
    }
}
