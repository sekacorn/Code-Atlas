package com.codeatlas.onboarding;

import com.codeatlas.onboarding.model.EvidenceRef;
import com.codeatlas.tools.FileRole;
import com.codeatlas.tools.Views;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

/**
 * Shared, side-effect-free helpers for the onboarding analyzers: language
 * detection from stable-id prefixes, evidence-reference construction, name
 * normalization (for the deliberately conservative cross-language name match) and
 * confidence bands. Kept in one place so every stage phrases things identically.
 */
final class OnboardingText {

    /** Upper bound when scanning "all entities of a kind"; also a documented limit. */
    static final int CANDIDATE_CAP = 1000;

    private OnboardingText() {
    }

    static boolean isJava(String stableId) {
        return stableId != null && stableId.startsWith("java:");
    }

    static boolean isAda(String stableId) {
        return stableId != null && stableId.startsWith("ada:");
    }

    /** The described language of an entity, or "other" when the report does not describe its language. */
    static String languageOf(String stableId, List<LanguageProfile> active) {
        return active.stream().map(LanguageProfile::language)
                .filter(l -> stableId != null && stableId.startsWith(l + ":"))
                .findFirst().orElse("other");
    }

    /** The path of the file that declares an entity, from its {@code path:line} location. */
    static String fileOf(Views.EntityView e) {
        return fileOf(e.location());
    }

    static String fileOf(String location) {
        return location.replaceFirst(":\\d+$", "");
    }

    /** The line of a {@code path:line} location, or 0 when there is none. */
    static int lineOf(String location) {
        String file = fileOf(location);
        return file.equals(location) ? 0 : Integer.parseInt(location.substring(file.length() + 1));
    }

    /** For example "used by 52 test and example files", from the files that use something. */
    static String usedBy(Set<String> files) {
        return usedBy(files, f -> FileRole.isTest(f) ? "test" : FileRole.isExample(f) ? "example" : "docs");
    }

    static String usedBy(Set<String> files, Function<String, String> kindOf) {
        List<String> kinds = files.stream().map(kindOf).distinct().sorted(Comparator.reverseOrder()).toList();
        String kind = kinds.size() < 2 ? String.join("", kinds)
                : String.join(", ", kinds.subList(0, kinds.size() - 1)) + " and " + kinds.get(kinds.size() - 1);
        return "used by " + files.size() + " " + kind + (files.size() == 1 ? " file" : " files");
    }

    static EvidenceRef ref(Views.EntityView e) {
        return new EvidenceRef(e.stableId(), e.location());
    }

    /** Lowercases and drops underscores, so Java {@code calculateRoute} and Ada
     *  {@code Calculate_Route} compare equal. Used only for clearly-labelled
     *  inferred cross-language candidates, never to assert a fact. */
    static String normalizeName(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replace("_", "");
    }

    /** The trailing token of a stable id (after the last colon). */
    static String shortId(String stableId) {
        int c = stableId.lastIndexOf(':');
        return c >= 0 ? stableId.substring(c + 1) : stableId;
    }

    static String band(double confidence) {
        String label = confidence >= 0.85 ? "High" : confidence >= 0.60 ? "Medium" : "Low";
        return label + String.format(Locale.ROOT, " (%.2f)", confidence);
    }
}
