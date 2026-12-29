package com.codeatlas.onboarding;

import com.codeatlas.analysis.AnalysisCoverage;
import com.codeatlas.model.Diagnostic;
import com.codeatlas.onboarding.model.ScanHealthSummary;
import com.codeatlas.tools.AtlasToolApi;

import java.util.ArrayList;
import java.util.List;

import static com.codeatlas.onboarding.OnboardingText.CANDIDATE_CAP;

/**
 * Stage 2: classify how well the scan understood the repository, with documented,
 * deterministic thresholds (never hiding incomplete analysis).
 *
 * <p>A saved scan has the same numbers as a new one, except the number of reused files,
 * which is not saved.
 *
 * <p>Thresholds: {@code FAILED} when no files were analyzed, or none of a described
 * language; {@code POOR} when more than a quarter of files failed to parse;
 * {@code PARTIAL} when anything was skipped/failed/not scanned or any
 * reference is unresolved/ambiguous; otherwise {@code HEALTHY}. A low resolution rate does not
 * lower the status, but a very low one adds a warning.
 */
final class ScanHealthAssessor {

    static final int POOR_FAILED_FILES_RATIO = 4; // failed*4 > discovered  ==  >25% failed

    /**
     * Below this rate, the code was perhaps not read correctly. Small code that uses mostly
     * libraries also has such a rate, so the warning needs enough files and references.
     */
    static final int WARNING_RESOLUTION_PERCENT = 10;
    static final int WARNING_MIN_FILES = 20;
    static final int WARNING_MIN_REFERENCES = 100;

    private static final String OUTSIDE_CODE = "Code Atlas reads only this repository, so it cannot link "
            + "references to code outside it, such as standard and third-party libraries.";

    private final AtlasToolApi api;
    private final List<LanguageHealth> languages;

    ScanHealthAssessor(AtlasToolApi api, List<LanguageProfile> active) {
        this.api = api;
        this.languages = active.stream().map(p -> p.health(api)).toList();
    }

    /** Health of a language whose parser is in every build and whose code names its types. */
    static LanguageHealth typedLanguage(AtlasToolApi api, String language) {
        int files = (int) api.searchEntities("", "FILE", null, CANDIDATE_CAP).value().stream()
                .filter(f -> f.language().equals(language)).count();
        return new LanguageHealth(files, files, "", OUTSIDE_CODE);
    }

    ScanHealthSummary assess(AnalysisCoverage c) {
        List<String> reasons = new ArrayList<>();
        if (c.filesReused() < 0) {
            reasons.add("this report uses a saved scan; the numbers are from that scan");
        }
        List<String> gaps = fileGaps();
        String status = classify(c, c.isPartial() || !gaps.isEmpty(), reasons);
        reasons.addAll(gaps);
        return new ScanHealthSummary(status, c.filesDiscovered(), c.filesAnalyzed(), c.filesReused(),
                c.filesSkipped(), c.filesFailed(), c.unsupportedFileTypes(),
                c.referencesResolved(), c.referencesUnresolved(), c.referencesAmbiguous(),
                c.resolutionRatePercent(), reasons, true);
    }

    /** What the scan recorded about files that are missing from the model, in one line for each kind. */
    private List<String> fileGaps() {
        return api.getDiagnostics().value().stream().filter(d -> Diagnostic.isFileGap(d.code()))
                .map(d -> d.message()).toList();
    }

    private String classify(AnalysisCoverage c, boolean partial, List<String> reasons) {
        if (c.filesAnalyzed() <= 0) {
            reasons.add("no files were analyzed");
            languages.stream().map(LanguageHealth::note).filter(n -> !n.isEmpty()).forEach(reasons::add);
            return ScanHealthSummary.FAILED;
        }
        List<String> notes = languages.stream().map(LanguageHealth::note).filter(n -> !n.isEmpty()).toList();
        if (languages.stream().anyMatch(l -> l.filesFound() > 0 && l.filesAnalyzed() == 0)) {
            // Other files were analyzed, but not the code that this report is about.
            reasons.addAll(notes);
            return ScanHealthSummary.FAILED;
        }
        reasons.add(c.resolutionRatePercent() + "% of references resolved");
        if (c.resolutionRatePercent() < WARNING_RESOLUTION_PERCENT && c.totalReferences() >= WARNING_MIN_REFERENCES
                && languages.stream().mapToInt(LanguageHealth::filesAnalyzed).sum() >= WARNING_MIN_FILES) {
            reasons.add("WARNING: Code Atlas may not have read this code correctly, because it linked only "
                    + c.resolutionRatePercent() + "% of the references.");
        }
        reasons.addAll(notes);
        if (c.referencesUnresolved() > 0) {
            languages.stream().map(LanguageHealth::unlinkedNote).filter(n -> !n.isEmpty()).distinct()
                    .forEach(reasons::add);
        }
        boolean poorFailed = c.filesFailed() * POOR_FAILED_FILES_RATIO > c.filesDiscovered();
        if (poorFailed) {
            reasons.add(c.filesFailed() + " of " + c.filesDiscovered() + " files failed to parse (>25%)");
            return ScanHealthSummary.POOR;
        }
        if (partial) {
            if (c.referencesUnresolved() > 0) {
                reasons.add(c.referencesUnresolved() + " unresolved reference(s)");
            }
            if (c.referencesAmbiguous() > 0) {
                reasons.add(c.referencesAmbiguous() + " ambiguous reference(s)");
            }
            if (c.filesFailed() > 0) {
                reasons.add(c.filesFailed() + " file(s) failed parsing");
            }
            return ScanHealthSummary.PARTIAL;
        }
        reasons.add("all analyzed references resolved");
        return ScanHealthSummary.HEALTHY;
    }
}
