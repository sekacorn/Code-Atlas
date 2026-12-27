package com.codeatlas.onboarding;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What a file is for, decided from its path alone. Only {@link #SOURCE} files belong in
 * the main reading list: a test or an example can use the code heavily without being
 * the code that a new developer must understand first.
 *
 * <p>The outermost folder with a known name decides, then the file name. A source
 * folder with one of these names therefore gets the wrong role.
 */
enum FileRole {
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

    private static final Set<String> TOOLING_FILES = Set.of("setup.py", "noxfile.py");

    /** The role of a file, given its path relative to the repository root. */
    static FileRole of(String path) {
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
}
