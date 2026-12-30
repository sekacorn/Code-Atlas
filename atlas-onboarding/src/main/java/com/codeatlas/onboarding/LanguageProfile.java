package com.codeatlas.onboarding;

import com.codeatlas.onboarding.model.ArchitectureOrientation;
import com.codeatlas.onboarding.model.CentralComponentSummary;
import com.codeatlas.onboarding.model.EntryPointSummary;
import com.codeatlas.onboarding.model.ExpertQuestion;
import com.codeatlas.onboarding.model.ProjectDescription;
import com.codeatlas.onboarding.model.ReadingRecommendation;
import com.codeatlas.onboarding.model.SystemInventory;
import com.codeatlas.tools.AtlasToolApi;
import com.codeatlas.tools.FileRole;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * What onboarding must know about one language. The stages keep the order, the scoring
 * and the evidence rules, and ask each active profile for the
 * parts that depend on the language. To add a language, write one class and add it to
 * {@link LanguageProfiles#ALL}.
 */
interface LanguageProfile {

    /** The language as the model records it, which is also the stable-id prefix, for example "java". */
    String language();

    /** The language name as the report shows it, for example "Java". */
    String displayName();

    /** Whether the report describes this language, given the number of files of each language. */
    boolean describes(Map<String, Integer> filesByLanguage);

    /**
     * Whether the {@link FileRole} of each file keeps tests, docs, examples and tooling out of
     * the whole report. False for Java and Ada: they keep tests out of the entry points, the
     * central components and the main steps of the reading order, but the inventory has all code.
     */
    boolean separatesFileRoles();

    LanguageHealth health(AtlasToolApi api);

    /** One short sentence on why some references of this language have no link. */
    default String whyUnlinked() {
        return "Code outside this repository, such as libraries, cannot be linked.";
    }

    /**
     * What the project file says about the project. Java and Ada give {@link ProjectDescription#NONE}:
     * the scan already reads their build files as modules, and their reports must not change.
     */
    ProjectDescription project(AtlasToolApi api);

    /** The inventory lines for this language, in report order. */
    List<SystemInventory.Category> inventory(AtlasToolApi api);

    /**
     * The probable entry points in this language, each with a structural marker as evidence.
     *
     * @param buildDeclared ids that a build file already declares as entry points; do not repeat them
     */
    List<EntryPointSummary> entryPoints(AtlasToolApi api, Set<String> buildDeclared);

    /** Modules, layers and stores. When several languages are active, the first one answers for all. */
    ArchitectureOrientation architecture(AtlasToolApi api);

    /**
     * The components to study first, with their scores. The stage merges the languages.
     *
     * @param scorer the shared score for types and packages; Python scores files by their imports instead
     */
    List<CentralComponentSummary> centralComponents(AtlasToolApi api, CentralComponentRanker.Scorer scorer);

    /**
     * The reading steps for this language in one phase. The planner numbers them and drops repeats.
     *
     * @param hasStart whether the project has an entry point outside tests, examples and benchmarks
     */
    List<ReadingRecommendation> readingSteps(AtlasToolApi api, ReadingPhase phase, boolean hasStart);

    /** One question for a specialist in this language, or empty when the evidence supports none. */
    Optional<ExpertQuestion> specialistQuestion(AtlasToolApi api, List<CentralComponentSummary> central);

    /** What the report cannot show for this language. Languages may share an entry. */
    List<String> limitations();
}
