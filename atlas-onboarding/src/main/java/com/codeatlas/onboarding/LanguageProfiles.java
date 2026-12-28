package com.codeatlas.onboarding;

import com.codeatlas.tools.AtlasToolApi;

import java.util.List;
import java.util.Map;

/** The languages that onboarding can describe, in report order. */
final class LanguageProfiles {

    static final List<LanguageProfile> ALL = List.of(new JavaProfile(), new AdaProfile(), new PythonProfile());

    private LanguageProfiles() {
    }

    /** The profiles that describe this repository. */
    static List<LanguageProfile> active(AtlasToolApi api) {
        Map<String, Integer> files = api.getRepositorySummary().value().filesByLanguage();
        return ALL.stream().filter(p -> p.describes(files)).toList();
    }

    /** Java and Ada are described together, and only they have cross-language boundary detection. */
    static boolean hasJavaOrAda(Map<String, Integer> filesByLanguage) {
        return filesByLanguage.getOrDefault("java", 0) + filesByLanguage.getOrDefault("ada", 0) > 0;
    }

    static boolean includesJavaAndAda(List<LanguageProfile> active) {
        return active.stream().anyMatch(p -> p.language().equals("java"));
    }

    /** Whether tests, docs, examples and tooling are kept apart from source code in this report. */
    static boolean separateFileRoles(List<LanguageProfile> active) {
        return !active.isEmpty() && active.stream().allMatch(LanguageProfile::separatesFileRoles);
    }
}
