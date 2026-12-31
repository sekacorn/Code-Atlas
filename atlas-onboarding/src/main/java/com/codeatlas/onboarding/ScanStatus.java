package com.codeatlas.onboarding;

import com.codeatlas.model.Diagnostic;
import com.codeatlas.onboarding.model.ScanHealthSummary;
import com.codeatlas.tools.AtlasToolApi;
import com.codeatlas.tools.Views;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * The result of a scan in plain sentences, for a reader who does not know the words of
 * {@link ScanHealthSummary}. The numbers are the same.
 *
 * @param needsAttention whether something is missing that the reader must know about
 * @param files          what was read and what failed
 * @param links          the link rate and what it means, or what to do when the code was not read
 * @param notAnalyzed    how many other files of each language the scan did not analyze
 * @param problems       what the scan recorded about files that are missing or not complete
 */
public record ScanStatus(boolean needsAttention, String files, String links,
                         Map<String, Integer> notAnalyzed, List<String> problems) {

    private static final int NAMED_FILES = 3;

    public ScanStatus {
        notAnalyzed = java.util.Collections.unmodifiableMap(new TreeMap<>(notAnalyzed));
        problems = List.copyOf(problems);
    }

    /** The files of one language: all, and those that the scan analyzed completely or has no parser for. */
    private record Counts(LanguageProfile language, long found, long analyzed, long skipped) {

        boolean noParser() {
            return skipped == found;
        }
    }

    public static ScanStatus of(AtlasToolApi api, ScanHealthSummary health) {
        List<Views.FileResult> results = api.getFileResults().value();
        List<LanguageProfile> active = LanguageProfiles.active(api);
        List<Counts> languages = active.stream()
                .map(p -> new Counts(p, count(results, p, null), count(results, p, "ANALYZED"),
                        count(results, p, "SKIPPED")))
                .filter(c -> c.found() > 0).toList();
        List<String> failed = results.stream()
                .filter(r -> r.status().equals("FAILED") || r.status().equals("UNREADABLE")
                        && active.stream().anyMatch(p -> p.language().equals(r.language())))
                .map(Views.FileResult::path).toList();
        List<String> problems = api.getDiagnostics().value().stream()
                .filter(d -> Diagnostic.isFileGap(d.code())).map(Diagnostic::message).toList();
        boolean notScanned = api.getDiagnostics().value().stream()
                .anyMatch(d -> d.code().equals(Diagnostic.FILES_NOT_SCANNED));

        List<Counts> unread = languages.stream().filter(Counts::noParser).toList();
        String files = read(languages, results) + " " + failed(failed)
                + (notScanned ? " Some files were not scanned." : "");
        boolean lowRate = health.reasons().stream().anyMatch(r -> r.startsWith("WARNING"));
        return new ScanStatus(!failed.isEmpty() || !problems.isEmpty() || !unread.isEmpty() || lowRate, files,
                unread.isEmpty() ? links(languages, health, lowRate) : whatToDo(unread.get(0).language()),
                results.stream().filter(r -> r.status().equals("SKIPPED") || r.status().equals("UNREADABLE"))
                        .filter(r -> !failed.contains(r.path()))
                        .collect(Collectors.toMap(Views.FileResult::language, r -> 1, Integer::sum, TreeMap::new)),
                problems);
    }

    private static long count(List<Views.FileResult> results, LanguageProfile language, String status) {
        return results.stream().filter(r -> r.language().equals(language.language()))
                .filter(r -> status == null || r.status().equals(status)).count();
    }

    private static String read(List<Counts> languages, List<Views.FileResult> results) {
        if (languages.isEmpty()) {
            long analyzed = results.stream().filter(r -> r.status().equals("ANALYZED")).count();
            return number(analyzed) + " of " + number(results.size()) + " files were read.";
        }
        List<String> parts = new ArrayList<>();
        for (Counts c : languages) {
            String name = c.language().displayName();
            if (c.noParser()) {
                parts.add("none of the " + number(c.found()) + " " + name + " files was read");
            } else if (c.analyzed() < c.found()) {
                parts.add(number(c.analyzed()) + " of " + number(c.found()) + " " + name
                        + " files were read completely");
            } else {
                parts.add(c.found() == 1 ? "the only " + name + " file was read"
                        : "all " + number(c.found()) + " " + name + " files were read");
            }
        }
        String sentence = String.join(", and ", parts);
        return sentence.substring(0, 1).toUpperCase(Locale.ROOT) + sentence.substring(1) + ".";
    }

    private static String failed(List<String> files) {
        if (files.isEmpty()) {
            return "No file failed.";
        }
        int more = files.size() - NAMED_FILES;
        return (files.size() == 1 ? "1 file failed: " : number(files.size()) + " files failed: ")
                + String.join(", ", files.stream().limit(NAMED_FILES).toList())
                + (more > 0 ? " and " + number(more) + " more" : "") + ".";
    }

    private static String links(List<Counts> languages, ScanHealthSummary health, boolean lowRate) {
        if (health.referencesResolved() + health.referencesUnresolved() + health.referencesAmbiguous() == 0) {
            return "The scan found no references to link.";
        }
        String rate = health.resolutionRatePercent() + "% of references are linked.";
        if (lowRate) {
            return rate + " This is very low, so Code Atlas may not have read this code correctly.";
        }
        return health.resolutionRatePercent() == 100 ? rate
                : rate + " " + languages.stream().map(c -> c.language().whyUnlinked()).distinct()
                        .collect(Collectors.joining(" "));
    }

    private static String whatToDo(LanguageProfile language) {
        return "The edition of Code Atlas that made this scan cannot read " + language.displayName()
                + ". Use the download with 'with-python' in its name, then scan the repository again.";
    }

    private static String number(long n) {
        return String.format(Locale.ROOT, "%,d", n);
    }
}
