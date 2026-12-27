package com.codeatlas.onboarding;

import com.codeatlas.onboarding.model.CentralComponentSummary;
import com.codeatlas.onboarding.model.EntryPointSummary;
import com.codeatlas.onboarding.model.ExpertQuestion;
import com.codeatlas.onboarding.model.ReadingRecommendation;
import com.codeatlas.onboarding.model.SystemInventory;
import com.codeatlas.tools.AtlasToolApi;
import com.codeatlas.tools.Views;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * What onboarding must know about one language. The stages keep the order, the scoring
 * and the evidence rules, and ask each profile in {@link LanguageProfiles#ALL} for the
 * parts that depend on the language. To add a language, write one class and add it to
 * that list.
 */
interface LanguageProfile {

    /** The language as the model records it, which is also the stable-id prefix, for example "java". */
    String language();

    /** The language name as the report shows it, for example "Java". */
    String displayName();

    /** The inventory lines for this language, in report order. */
    List<SystemInventory.Category> inventory(AtlasToolApi api);

    /**
     * The probable entry points in this language, each with a structural marker as evidence.
     *
     * @param buildDeclared ids that a build file already declares as entry points; do not repeat them
     */
    List<EntryPointSummary> entryPoints(AtlasToolApi api, Set<String> buildDeclared);

    /** The components that may enter the central-component ranking. The stage scores them. */
    List<Views.EntityView> rankingCandidates(AtlasToolApi api);

    /** The reading steps for this language in one phase. The planner numbers them and drops repeats. */
    List<ReadingRecommendation> readingSteps(AtlasToolApi api, ReadingPhase phase);

    /** One question for a specialist in this language, or empty when the evidence supports none. */
    Optional<ExpertQuestion> specialistQuestion(AtlasToolApi api, List<CentralComponentSummary> central);
}
