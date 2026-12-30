package com.codeatlas.onboarding;

import com.codeatlas.onboarding.model.EntryPointSummary;
import com.codeatlas.tools.AtlasToolApi;
import com.codeatlas.tools.FileLinks;
import com.codeatlas.tools.FileRole;
import com.codeatlas.tools.Views;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Finds the Java code that shows, measures or tests a project, also below {@code src/main/java}.
 *
 * <p>A name alone proves nothing: the product code of an application can be in a package such as
 * {@code samples}. So the name of a module or package only makes a folder a candidate. The folder
 * is side code when all of these are true:
 * <ul>
 *   <li>no other source file uses it, and it uses other source files;</li>
 *   <li>it is not most of the code: of the project for a module, of its source folder for a package;</li>
 *   <li>a package has a program, which is a {@code main(String[])} method.</li>
 * </ul>
 * A folder with two or more files such as {@code ParseBenchmark.java}, which are at least half of
 * its files, is a candidate too, and needs a program. The links are the exact ones of {@link FileLinks}.
 */
final class JavaSideCode {

    /** What side code is for. The order is the order in the report. */
    enum Kind {
        EXAMPLE("example"), BENCHMARK("benchmark"), TEST("test");

        final String word;

        Kind(String word) {
            this.word = word;
        }
    }

    private static final Map<String, Kind> NAMES = Map.ofEntries(
            Map.entry("example", Kind.EXAMPLE), Map.entry("examples", Kind.EXAMPLE),
            Map.entry("sample", Kind.EXAMPLE), Map.entry("samples", Kind.EXAMPLE),
            Map.entry("demo", Kind.EXAMPLE), Map.entry("demos", Kind.EXAMPLE),
            Map.entry("benchmark", Kind.BENCHMARK), Map.entry("benchmarks", Kind.BENCHMARK),
            Map.entry("jmh", Kind.BENCHMARK), Map.entry("test", Kind.TEST), Map.entry("tests", Kind.TEST));

    /** @param scope the folder that has the code to compare with, "" for the project */
    private record Candidate(String folder, Kind kind, String scope, boolean needsProgram) {
    }

    private final Map<String, Kind> kindOfFile = new TreeMap<>();

    JavaSideCode(AtlasToolApi api) {
        List<EntryPointSummary> mains = new ArrayList<>();
        JavaProfile.mains(api, mains);
        Set<String> programs = mains.stream().map(m -> OnboardingText.fileOf(m.location())).collect(Collectors.toSet());
        Set<String> source = api.getFileResults().value().stream().filter(f -> f.language().equals("java"))
                .map(Views.FileResult::path).filter(f -> !FileRole.isTest(f) && !FileRole.isExample(f))
                .collect(Collectors.toCollection(TreeSet::new));
        List<FileLinks.Link> links = api.getFileLinks().value().all().stream()
                .filter(l -> source.contains(l.from()) && source.contains(l.to())).toList();
        List<Candidate> left = new ArrayList<>(candidates(source));
        // Side code can use other side code, so each find can make another one possible.
        boolean found = true;
        while (found) {
            List<Candidate> now = left.stream().filter(c -> isSideCode(c, source, links, programs)).toList();
            now.forEach(c -> source.stream().filter(f -> f.startsWith(c.folder()))
                    .forEach(f -> kindOfFile.putIfAbsent(f, c.kind())));
            found = left.removeAll(now);
        }
    }

    /** The kind of a file, also from its path alone, or null for source code. */
    Kind of(String file) {
        return FileRole.isTest(file) ? Kind.TEST : FileRole.isExample(file) ? Kind.EXAMPLE : kindOfFile.get(file);
    }

    boolean isSource(String file) {
        return of(file) == null;
    }

    private boolean isSideCode(Candidate c, Set<String> source, List<FileLinks.Link> links, Set<String> programs) {
        Predicate<String> inside = f -> f.startsWith(c.folder());
        long size = source.stream().filter(inside).count();
        long all = source.stream().filter(f -> f.startsWith(c.scope())).count();
        return size * 2 <= all
                && (!c.needsProgram() || programs.stream().anyMatch(inside))
                && links.stream().anyMatch(l -> inside.test(l.from()) && !inside.test(l.to()))
                && links.stream().noneMatch(l -> inside.test(l.to()) && !inside.test(l.from())
                && !kindOfFile.containsKey(l.from()));
    }

    /** The outer folders come first. */
    private static Set<Candidate> candidates(Set<String> source) {
        Set<Candidate> out = new LinkedHashSet<>();
        Map<String, Integer> files = new TreeMap<>();
        Map<String, Integer> benchmarks = new TreeMap<>();
        for (String file : source) {
            String[] folders = file.substring(0, file.lastIndexOf('/') + 1).split("/");
            int src = Arrays.asList(folders).indexOf("src");
            // In "module/src/main/java/org/shop", the packages start after "java".
            int packages = src < 0 ? 0 : Math.min(src + 3, folders.length);
            String scope = path(folders, packages);
            for (int i = 0; i < folders.length; i++) {
                Kind kind = i >= packages ? NAMES.get(folders[i].toLowerCase(Locale.ROOT))
                        : i < src ? kindOfModule(folders[i])
                        : i == src + 1 && folders[i + 1].equals("java") ? kindOfSourceSet(folders[i]) : null;
                if (kind != null) {
                    out.add(new Candidate(path(folders, i + 1), kind, i >= packages ? scope : "", i >= packages));
                }
            }
            String folder = path(folders, folders.length);
            files.merge(folder, 1, Integer::sum);
            benchmarks.merge(folder, file.matches(".*[^/]Benchmarks?\\.java") ? 1 : 0, Integer::sum);
        }
        benchmarks.forEach((folder, n) -> {
            if (n >= 2 && n * 2 >= files.get(folder)) {
                out.add(new Candidate(folder, Kind.BENCHMARK, "", true));
            }
        });
        return out;
    }

    private static String path(String[] folders, int count) {
        return count == 0 || folders[0].isEmpty() ? "" : String.join("/", Arrays.copyOf(folders, count)) + "/";
    }

    /** "shop-examples" and "test-shrinker", but not "spring-test", which is a product that helps with tests. */
    private static Kind kindOfModule(String name) {
        String[] words = name.toLowerCase(Locale.ROOT).split("[-_.]");
        Kind last = words.length == 0 ? null : NAMES.get(words[words.length - 1]);
        return words.length > 0 && Set.of("test", "tests").contains(words[0]) ? Kind.TEST
                : last == Kind.TEST && !words[words.length - 1].equals("tests") ? null : last;
    }

    /** Gradle projects have source folders such as "src/jmh" and "src/integrationTest". */
    private static Kind kindOfSourceSet(String name) {
        return name.endsWith("Test") || name.startsWith("test") ? Kind.TEST : NAMES.get(name);
    }
}
