package com.codeatlas.onboarding;

import com.codeatlas.analysis.AnalysisCoverage;
import com.codeatlas.model.Diagnostic;
import com.codeatlas.onboarding.model.ScanHealthSummary;
import com.codeatlas.tools.AtlasToolApi;
import com.codeatlas.tools.Views;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import static com.codeatlas.onboarding.OnboardingText.CANDIDATE_CAP;

/**
 * Stage 2: classify how well the scan understood the repository, with documented,
 * deterministic thresholds (never hiding incomplete analysis).
 *
 * <p>Exact file buckets (analyzed/reused/skipped/failed) are only available when
 * onboarding ran the scan itself; when reusing a persisted scan, file counts are
 * derived from the model and labelled as derived, never presented as exact. The
 * references are counted again from the saved ones, with the same result as in the scan.
 *
 * <p>Thresholds: {@code FAILED} when no files were analyzed, or none of a described
 * language; {@code POOR} when the resolution rate is below the limit of the described
 * languages (60%, except for Python, which has no limit) or (with exact counts) more than a quarter of files
 * failed to parse; {@code PARTIAL} when anything was skipped/failed/not scanned or any
 * reference is unresolved/ambiguous; otherwise {@code HEALTHY}.
 */
final class ScanHealthAssessor {

    static final int POOR_RESOLUTION_PERCENT = 60;
    static final int POOR_FAILED_FILES_RATIO = 4; // failed*4 > discovered  ==  >25% failed

    private final AtlasToolApi api;
    private final Supplier<Views.ReferenceCounts> savedReferences;
    private final List<LanguageHealth> languages;
    private final int minResolutionPercent;

    ScanHealthAssessor(AtlasToolApi api, List<LanguageProfile> active,
                       Supplier<Views.ReferenceCounts> savedReferences) {
        this.api = api;
        this.savedReferences = savedReferences;
        this.languages = active.stream().map(p -> p.health(api)).toList();
        this.minResolutionPercent = languages.stream().mapToInt(LanguageHealth::minResolutionPercent)
                .min().orElse(POOR_RESOLUTION_PERCENT);
    }

    /** Health of a language whose parser is in every build and whose code names its types. */
    static LanguageHealth typedLanguage(AtlasToolApi api, String language) {
        int files = (int) api.searchEntities("", "FILE", null, CANDIDATE_CAP).value().stream()
                .filter(f -> f.language().equals(language)).count();
        return new LanguageHealth(files, files, POOR_RESOLUTION_PERCENT, "");
    }

    ScanHealthSummary assess(AnalysisCoverage exactCoverage) {
        if (exactCoverage != null) {
            return fromExact(exactCoverage);
        }
        return derived();
    }

    /** What the scan recorded about files that are missing from the model, in one line for each kind. */
    private List<String> fileGaps() {
        return api.getDiagnostics().value().stream().filter(d -> Diagnostic.isFileGap(d.code()))
                .map(d -> d.message()).toList();
    }

    private ScanHealthSummary fromExact(AnalysisCoverage c) {
        List<String> reasons = new ArrayList<>();
        String status = classify(c.filesAnalyzed(), c.resolutionRatePercent(), c.filesDiscovered(),
                c.filesFailed(), c.isPartial(), c.referencesUnresolved(), c.referencesAmbiguous(), reasons, true);
        reasons.addAll(fileGaps());
        return new ScanHealthSummary(status, c.filesDiscovered(), c.filesAnalyzed(), c.filesReused(),
                c.filesSkipped(), c.filesFailed(), c.unsupportedFileTypes(),
                c.referencesResolved(), c.referencesUnresolved(), c.referencesAmbiguous(),
                c.resolutionRatePercent(), reasons, true);
    }

    private ScanHealthSummary derived() {
        Views.ReferenceCounts refs = savedReferences.get();
        int filesDiscovered = api.searchEntities("", "FILE", null, CANDIDATE_CAP).totalMatches();
        int filesAnalyzed = languages.stream().mapToInt(LanguageHealth::filesAnalyzed).sum();
        List<String> gaps = fileGaps();
        boolean partialish = !gaps.isEmpty() || refs.unresolved() > 0 || refs.ambiguous() > 0 || filesAnalyzed < filesDiscovered;
        List<String> reasons = new ArrayList<>();
        reasons.add("file counts and resolution rate derived from the persisted model (reused scan)");
        String status = classify(filesAnalyzed, refs.resolutionRatePercent(), filesDiscovered,
                -1, partialish, refs.unresolved(), refs.ambiguous(), reasons, false);
        reasons.addAll(gaps);
        return new ScanHealthSummary(status, filesDiscovered, filesAnalyzed, -1, -1, -1, -1,
                refs.resolved(), refs.unresolved(), refs.ambiguous(), refs.resolutionRatePercent(),
                reasons, false);
    }

    private String classify(int filesAnalyzed, int resolutionPercent, int filesDiscovered,
                            int filesFailed, boolean partial, int unresolved, int ambiguous,
                            List<String> reasons, boolean exact) {
        if (filesAnalyzed <= 0) {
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
        reasons.add(resolutionPercent + "% of references resolved");
        reasons.addAll(notes);
        boolean poorFailed = exact && filesDiscovered > 0
                && filesFailed * POOR_FAILED_FILES_RATIO > filesDiscovered;
        if (resolutionPercent < minResolutionPercent || poorFailed) {
            if (resolutionPercent < minResolutionPercent) {
                reasons.add("resolution rate below " + minResolutionPercent + "%");
            }
            if (poorFailed) {
                reasons.add(filesFailed + " of " + filesDiscovered + " files failed to parse (>25%)");
            }
            return ScanHealthSummary.POOR;
        }
        if (partial) {
            if (unresolved > 0) {
                reasons.add(unresolved + " unresolved reference(s)");
            }
            if (ambiguous > 0) {
                reasons.add(ambiguous + " ambiguous reference(s)");
            }
            if (exact && filesFailed > 0) {
                reasons.add(filesFailed + " file(s) failed parsing");
            }
            return ScanHealthSummary.PARTIAL;
        }
        reasons.add("all analyzed references resolved");
        return ScanHealthSummary.HEALTHY;
    }
}
