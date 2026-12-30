package com.codeatlas.tools;

import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What a file is for, decided from its path alone. Only {@link #SOURCE} files belong in
 * the main reading list: a test or an example can use the code heavily without being
 * the code that a new developer must understand first.
 *
 * <p>The outermost folder with a known name decides, then the file name. A source
 * folder with one of these names therefore gets the wrong role.
 *
 * <p>{@link #of} fits Python. {@link #isTest} and {@link #isExample} also know the folders of
 * Java and Ada projects, so every report and page must use them to keep tests apart.
 */
public enum FileRole {
    SOURCE, TEST, DOCS, EXAMPLE, TOOLING;

    private static final Map<String, FileRole> FOLDERS = Map.ofEntries(
            Map.entry("test", TEST), Map.entry("tests", TEST),
            Map.entry("doc", DOCS), Map.entry("docs", DOCS),
            Map.entry("example", EXAMPLE), Map.entry("examples", EXAMPLE),
            Map.entry("sample", EXAMPLE), Map.entry("samples", EXAMPLE),
            Map.entry("demo", EXAMPLE), Map.entry("demos", EXAMPLE),
            Map.entry("script", TOOLING), Map.entry("scripts", TOOLING),
            Map.entry("tools", TOOLING), Map.entry("benchmarks", TOOLING),
            Map.entry("ci", TOOLING), Map.entry(".github", TOOLING));

    /** Many Java projects have a package such as "com.example". This name does not make the code an example. */
    private static final Pattern PACKAGE_NAMED_EXAMPLE = Pattern.compile("(^|/)(?:com|org|net)/example(?=/)");
    private static final Set<String> TEST_FOLDERS = Set.of("test", "tests", "testsuite");
    private static final Set<String> TOOLING_FILES = Set.of("setup.py", "noxfile.py");

    /** The role of a file, given its path relative to the repository root. */
    public static FileRole of(String path) {
        String[] parts = path.replace('\\', '/').toLowerCase(Locale.ROOT).split("/");
        for (int i = 0; i < parts.length - 1; i++) {
            FileRole role = FOLDERS.get(parts[i]);
            if (role != null) {
                return role;
            }
        }
        String name = parts[parts.length - 1];
        if (name.startsWith("test_") || name.endsWith("_test.py") || name.equals("conftest.py")) {
            return TEST;
        }
        return TOOLING_FILES.contains(name) ? TOOLING : SOURCE;
    }

    /** A file in an example folder. A folder below "src" is a package, such as "org/example", and does not count. */
    public static boolean isExample(String path) {
        int source = ("/" + path).indexOf("/src/");
        String start = source < 0 ? path : path.substring(0, source);
        return !isTest(path) && of(PACKAGE_NAMED_EXAMPLE.matcher(start).replaceAll("$1")) == EXAMPLE;
    }

    /** A file in a documentation folder, or a text such as a README. Folders below "src" are packages. */
    public static boolean isDocs(String path) {
        int source = ("/" + path).indexOf("/src/");
        String lower = path.toLowerCase(Locale.ROOT);
        return !isTest(path) && !isExample(path) && (source < 0 && of(path) == DOCS
                || lower.endsWith(".md") || lower.endsWith(".rst") || lower.endsWith(".adoc"));
    }

    /**
     * A file in a folder with the name "test" or "tests", or with the name of a Python test. The
     * main source folder of Maven and Gradle has no tests, only packages that can have such a name.
     */
    public static boolean isTest(String path) {
        if (("/" + path).contains("/src/main/")) {
            return false;
        }
        String[] parts = path.replace('\\', '/').toLowerCase(Locale.ROOT).split("/");
        return Arrays.stream(parts, 0, parts.length - 1).anyMatch(TEST_FOLDERS::contains)
                || of(path) == TEST;
    }
}
