package com.codeatlas.onboarding;

import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.tools.AtlasToolApi;
import com.codeatlas.tools.FileRole;
import com.codeatlas.tools.Views;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Ranks the Python source files by how much a new developer needs them.
 *
 * <p>The score is {@code 4*sqrt(importing files) + 3*sqrt(imported files)
 * + sqrt(complexity, at most 400)/2 + 3 if the package API uses the file}. The square
 * roots stop one utility file that everything imports from winning. Only imports between
 * source files count, so tests and examples cannot lift a file in this score. The reading
 * order mixes the best files with the {@link PythonFrontDoors}, which tests and examples show.
 *
 * <p>Imports are matched to files by their full recorded name. The linked edges are not
 * used, because the linker may match a name to a different file by its last part alone.
 */
final class PythonRanking {

    /** Files between the package file and the command-line file in the reading order. */
    private static final int CORE_FILES = 7;
    /** A package file with less code than this only passes names on. */
    private static final int MIN_PACKAGE_FILE_LINES = 50;

    /** One front door, then two core files, and so on: a reader sees how the code is used and how it works. */
    private static final int FRONT_DOOR_EVERY = 3;

    /**
     * One file to read.
     *
     * @param extendedBy the file whose class extends a class in this one, or null
     * @param usedBy     for a front door, the files that use it as text; otherwise null
     */
    record Step(String file, String extendedBy, String usedBy) {
    }

    private final AtlasToolApi api;
    private final PythonCode code;
    private final List<String> source;
    private final Map<String, String> fileOfModule = new HashMap<>();
    private final Map<String, Set<String>> modulesUnderSrc = new HashMap<>();
    private final Map<String, Set<String>> importsOf = new HashMap<>();
    private final Map<String, Set<String>> importersOf = new HashMap<>();
    private final Map<String, Integer> complexity = new HashMap<>();
    private final Map<String, List<Views.EntityView>> declarations = new HashMap<>();
    private final Set<String> packageApi = new TreeSet<>();
    private final Set<String> parsed = new TreeSet<>();

    PythonRanking(AtlasToolApi api) {
        this.api = api;
        this.code = new PythonCode(api);
        this.source = code.files(role -> role == FileRole.SOURCE);
        for (String file : code.files(role -> true)) {
            String module = PythonCode.moduleName(file);
            fileOfModule.put(module, file);
            if (!PythonCode.importName(file).equals(module)) {
                modulesUnderSrc.computeIfAbsent(PythonCode.importName(file), k -> new TreeSet<>()).add(module);
            }
        }
        Set<String> sourceFiles = new TreeSet<>(source);
        for (String file : source) {
            for (Views.ImportView i : code.imports(file)) {
                fileFor(i.importedName()).filter(t -> !t.equals(file) && sourceFiles.contains(t)).ifPresent(t -> {
                    importsOf.computeIfAbsent(file, k -> new TreeSet<>()).add(t);
                    importersOf.computeIfAbsent(t, k -> new TreeSet<>()).add(file);
                });
            }
        }
        PythonCode.search(api, EntityKind.NAMESPACE).forEach(m -> parsed.add(OnboardingText.fileOf(m)));
        for (EntityKind kind : List.of(EntityKind.CLASS, EntityKind.FUNCTION, EntityKind.METHOD)) {
            for (Views.EntityView e : PythonCode.search(api, kind)) {
                String file = OnboardingText.fileOf(e);
                complexity.merge(file, number(e, Entity.Attributes.CYCLOMATIC_COMPLEXITY), Integer::sum);
                if (kind != EntityKind.METHOD) {
                    declarations.computeIfAbsent(file, k -> new ArrayList<>()).add(e);
                }
            }
        }
        code.packages().forEach(p -> packageApi.addAll(importsOf.getOrDefault(p, Set.of())));
    }

    /** The file that an absolute import name refers to; {@code shop.db.connect} is found in {@code shop/db.py}. */
    Optional<String> fileFor(String importedName) {
        for (String name = importedName; !name.isEmpty();
                name = name.contains(".") ? name.substring(0, name.lastIndexOf('.')) : "") {
            Set<String> underSrc = modulesUnderSrc.getOrDefault(name, Set.of());
            if (fileOfModule.containsKey(name)) {
                return Optional.of(fileOfModule.get(name));
            }
            if (underSrc.size() == 1) {
                return Optional.of(fileOfModule.get(underSrc.iterator().next()));
            }
        }
        return Optional.empty();
    }

    double score(String file) {
        return 4 * Math.sqrt(importers(file)) + 3 * Math.sqrt(importsOf.getOrDefault(file, Set.of()).size())
                + Math.sqrt(Math.min(complexity(file), 400)) / 2 + (packageApi.contains(file) ? 3 : 0);
    }

    int importers(String file) {
        return importersOf.getOrDefault(file, Set.of()).size();
    }

    int complexity(String file) {
        return complexity.getOrDefault(file, 0);
    }

    Set<String> importsOf(String file) {
        return importsOf.getOrDefault(file, Set.of());
    }

    Set<String> importersOf(String file) {
        return importersOf.getOrDefault(file, Set.of());
    }

    String basis(String file) {
        return "imported by " + importers(file) + " source file(s), imports " + importsOf(file).size()
                + ", total complexity " + complexity(file)
                + (packageApi.contains(file) ? ", used by the package API" : "");
    }

    /** Up to three public classes and functions, the largest first. */
    String defines(String file) {
        if (!parsed.contains(file)) {
            return "content not analyzed";
        }
        List<String> names = declarations.getOrDefault(file, List.of()).stream()
                .filter(e -> !e.name().startsWith("_"))
                .sorted(Comparator.comparingInt((Views.EntityView e) -> -number(e, Entity.Attributes.LINES_OF_CODE))
                        .thenComparing(Views.EntityView::stableId))
                .limit(3).map(Views.EntityView::name).toList();
        return names.isEmpty() ? "defines no public class or function" : "defines " + String.join(", ", names);
    }

    /** Source files, the highest score first. Package files that only pass names on are left out. */
    List<String> ranked() {
        return source.stream()
                .filter(f -> score(f) > 0)
                .filter(f -> !f.endsWith("__init__.py") || declaredLines(f) > MIN_PACKAGE_FILE_LINES)
                .sorted(Comparator.comparingDouble((String f) -> -score(f)).thenComparing(Comparator.naturalOrder()))
                .toList();
    }

    /** The {@code __init__.py} of the largest source package. */
    Optional<String> packageFile() {
        return code.packages().stream().findFirst();
    }

    /**
     * The files between the package file and the command-line file. One front door comes before
     * two core files, and so on, and each file is followed by the file of its base class. In a
     * large framework the best file of each sub-package comes first, without base classes.
     */
    List<Step> core() {
        Set<String> seen = new TreeSet<>();
        packageFile().ifPresent(seen::add);
        commandFile().ifPresent(seen::add);
        PythonFrontDoors frontDoors = new PythonFrontDoors(api, code, this);
        List<Step> out = new ArrayList<>();
        boolean framework = frontDoors.usersMeetSubPackages();
        if (framework) {
            for (PythonFrontDoors.Door d : frontDoors.bestOfEachPackage(seen)) {
                seen.add(d.file());
                out.add(new Step(d.file(), null, d.usedBy()));
            }
        }
        Deque<Step> doors = new ArrayDeque<>();
        if (!framework) {
            frontDoors.ranked().forEach(d -> doors.add(new Step(d.file(), null, d.usedBy())));
        }
        Deque<Step> core = new ArrayDeque<>();
        ranked().forEach(f -> core.add(new Step(f, null, null)));
        for (int turn = 0; out.size() < CORE_FILES; turn++) {
            doors.removeIf(s -> seen.contains(s.file()));
            core.removeIf(s -> seen.contains(s.file()));
            boolean door = turn % FRONT_DOOR_EVERY == 0 && !doors.isEmpty() || core.isEmpty();
            Step step = (door ? doors : core).poll();
            if (step == null) {
                break;
            }
            for (Step next = step; next != null && seen.add(next.file()); ) {
                out.add(next);
                String extending = next.file();
                next = framework ? null : mainBaseFile(extending).map(b -> new Step(b, extending, null)).orElse(null);
            }
        }
        return out.stream().limit(CORE_FILES).toList();
    }

    /** What {@code python -m} runs: the first source file that {@code __main__.py} imports, or the file itself. */
    Optional<String> commandFile() {
        String preferred = packageFile().map(p -> p.replace("__init__.py", "__main__.py")).orElse("__main__.py");
        return source.stream().filter(f -> f.equals("__main__.py") || f.endsWith("/__main__.py"))
                .min(Comparator.comparing((String f) -> !f.equals(preferred)).thenComparing(Comparator.naturalOrder()))
                .map(main -> code.imports(main).stream()
                        .sorted(Comparator.comparingInt(i -> OnboardingText.lineOf(i.location())))
                        .flatMap(i -> fileFor(i.importedName()).stream())
                        .filter(f -> importsOf(main).contains(f) && !packageFile().equals(Optional.of(f)))
                        .findFirst().orElse(main));
    }

    /** Test files named after the given files, in the same order. */
    List<String> testsFor(List<String> files) {
        List<String> tests = code.files(role -> role == FileRole.TEST);
        List<String> out = new ArrayList<>();
        for (String file : files) {
            String name = file.substring(file.lastIndexOf('/') + 1).replace(".py", "");
            tests.stream().filter(t -> t.endsWith("/test_" + name + ".py") || t.endsWith("/" + name + "_test.py"))
                    .forEach(out::add);
        }
        return out.stream().distinct().toList();
    }

    /** The highest-scored file that a class in this file extends. The file must also import it. */
    private Optional<String> mainBaseFile(String file) {
        return declarations.getOrDefault(file, List.of()).stream()
                .filter(e -> e.kind().equals("CLASS"))
                .flatMap(c -> api.getDependencies(c.stableId(), Integer.MAX_VALUE).value().stream())
                .filter(n -> n.edge().kind().equals("INHERITS"))
                .map(n -> OnboardingText.fileOf(n.entity()))
                .filter(importsOf(file)::contains)
                .distinct()
                .min(Comparator.comparingDouble((String f) -> -score(f)).thenComparing(Comparator.naturalOrder()));
    }

    private int declaredLines(String file) {
        return declarations.getOrDefault(file, List.of()).stream()
                .mapToInt(e -> number(e, Entity.Attributes.LINES_OF_CODE)).sum();
    }

    private static int number(Views.EntityView e, String attribute) {
        return Integer.parseInt(e.attributes().getOrDefault(attribute, "0"));
    }
}
