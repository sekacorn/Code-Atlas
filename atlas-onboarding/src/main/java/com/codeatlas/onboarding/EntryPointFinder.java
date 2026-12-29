package com.codeatlas.onboarding;

import com.codeatlas.onboarding.model.EntryPointCategory;
import com.codeatlas.onboarding.model.EntryPointSummary;
import com.codeatlas.onboarding.model.EvidenceRef;
import com.codeatlas.tools.AtlasToolApi;
import com.codeatlas.tools.FileRole;
import com.codeatlas.tools.Views;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static com.codeatlas.onboarding.OnboardingText.CANDIDATE_CAP;
import static com.codeatlas.onboarding.OnboardingText.ref;

/**
 * Stage 4: probable application entry points, discovered from structural markers
 * only - never from a method's name. This stage reads the mains that build files
 * declare; each {@link LanguageProfile} supplies the markers of its language.
 * Everything is cited; naming-only guesses are excluded. An entry point in an example or in
 * a test comes after those of the product, and its type says where it is.
 */
final class EntryPointFinder {

    private final AtlasToolApi api;
    private final List<LanguageProfile> active;

    EntryPointFinder(AtlasToolApi api, List<LanguageProfile> active) {
        this.api = api;
        this.active = active;
    }

    List<EntryPointSummary> find() {
        List<EntryPointSummary> out = new ArrayList<>();
        // Build-declared mains come first: a build file declaring an entry point is
        // direct evidence, so those units must not also be reported as inferred.
        Set<String> declared = buildDeclaredMains(out);
        for (LanguageProfile profile : active) {
            out.addAll(profile.entryPoints(api, declared));
        }
        out.replaceAll(EntryPointFinder::withPlace);
        out.sort(Comparator.comparingInt(EntryPointFinder::place).thenComparing(EntryPointSummary::language)
                .thenComparing(EntryPointSummary::type)
                .thenComparing(EntryPointSummary::stableId));
        return List.copyOf(out);
    }

    private static final int PRODUCT = 0;
    private static final int EXAMPLE = 1;
    private static final int TEST = 2;

    /** Languages whose entry points in tests and examples are marked here. Python marks its own. */
    private static final Set<String> MARKED_LANGUAGES = Set.of("java");

    private static int place(EntryPointSummary e) {
        String file = OnboardingText.fileOf(e.location());
        return !MARKED_LANGUAGES.contains(e.language()) ? PRODUCT
                : FileRole.isTest(file) ? TEST : FileRole.isExample(file) ? EXAMPLE : PRODUCT;
    }

    static boolean isInTest(EntryPointSummary e) {
        return place(e) == TEST;
    }

    static boolean isInExample(EntryPointSummary e) {
        return place(e) == EXAMPLE;
    }

    /** The type of an entry point in a test or an example says so. */
    private static EntryPointSummary withPlace(EntryPointSummary e) {
        return place(e) == PRODUCT ? e : new EntryPointSummary(e.stableId(), e.displayName(), e.language(),
                e.category(), e.type() + (isInTest(e) ? " in a test" : " in an example"), e.location(),
                e.evidence(), e.confidence(), e.resolutionStatus());
    }

    /**
     * Entry points a build file <em>declares</em> (e.g. a GNAT project's
     * {@code for Main use (...)}). This is the strongest entry-point evidence there
     * is — no naming or shape heuristic involved.
     */
    private Set<String> buildDeclaredMains(List<EntryPointSummary> out) {
        Set<String> declared = new TreeSet<>();
        for (Views.EntityView module : api.searchEntities("", "MODULE", null, CANDIDATE_CAP).value()) {
            String system = module.attributes().getOrDefault("buildSystem", "build");
            String buildFile = module.attributes().getOrDefault("buildFile", module.qualifiedName());
            for (Views.NeighborView n : api.getDependencies(module.stableId(), CANDIDATE_CAP).value()) {
                if (!n.edge().kind().equals("DECLARES_MAIN") || !declared.add(n.entity().stableId())) {
                    continue;
                }
                out.add(new EntryPointSummary(n.entity().stableId(), n.entity().qualifiedName(),
                        OnboardingText.languageOf(n.entity().stableId(), active), EntryPointCategory.MAIN,
                        "Build-declared main (" + system + ")", n.entity().location(),
                        List.of(new EvidenceRef(module.stableId(), n.edge().evidence()),
                                ref(n.entity())),
                        "High - declared as a main unit by " + buildFile, "DISCOVERED"));
            }
        }
        return declared;
    }
}
