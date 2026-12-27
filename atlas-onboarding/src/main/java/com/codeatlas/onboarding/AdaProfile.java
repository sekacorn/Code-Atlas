package com.codeatlas.onboarding;

import com.codeatlas.agents.OrientationAgent;
import com.codeatlas.model.Entity;
import com.codeatlas.onboarding.model.ArchitectureOrientation;
import com.codeatlas.onboarding.model.CentralComponentSummary;
import com.codeatlas.onboarding.model.EntryPointCategory;
import com.codeatlas.onboarding.model.EntryPointSummary;
import com.codeatlas.onboarding.model.ExpertQuestion;
import com.codeatlas.onboarding.model.ProjectDescription;
import com.codeatlas.onboarding.model.ReadingRecommendation;
import com.codeatlas.onboarding.model.SystemInventory;
import com.codeatlas.tools.AtlasToolApi;
import com.codeatlas.tools.Views;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static com.codeatlas.onboarding.OnboardingText.CANDIDATE_CAP;
import static com.codeatlas.onboarding.OnboardingText.ref;
import static com.codeatlas.onboarding.ReadingOrderPlanner.firstById;
import static com.codeatlas.onboarding.ReadingOrderPlanner.step;
import static com.codeatlas.onboarding.SystemInventoryBuilder.category;

/** Ada: packages and their state, library-level main procedures and tasks. */
final class AdaProfile implements LanguageProfile {

    @Override
    public String language() {
        return "ada";
    }

    @Override
    public String displayName() {
        return "Ada";
    }

    @Override
    public boolean describes(Map<String, Integer> filesByLanguage) {
        return LanguageProfiles.hasJavaOrAda(filesByLanguage);
    }

    @Override
    public boolean separatesFileRoles() {
        return false;
    }

    @Override
    public ProjectDescription project(AtlasToolApi api) {
        return ProjectDescription.NONE;
    }

    @Override
    public LanguageHealth health(AtlasToolApi api) {
        return ScanHealthAssessor.typedLanguage(api, "ada");
    }

    @Override
    public List<SystemInventory.Category> inventory(AtlasToolApi api) {
        return List.of(
                category(api, "Ada packages", "ada", "PACKAGE"),
                category(api, "Ada procedures & functions", "ada", "PROCEDURE", "FUNCTION"),
                category(api, "Ada tasks & protected types", "ada", "TASK", "PROTECTED_TYPE"),
                category(api, "Ada package state (variables)", "ada", "VARIABLE"));
    }

    @Override
    public List<EntryPointSummary> entryPoints(AtlasToolApi api, Set<String> buildDeclared) {
        List<EntryPointSummary> out = new ArrayList<>();
        mains(api, out, buildDeclared);
        tasks(api, out);
        return out;
    }

    @Override
    public ArchitectureOrientation architecture(AtlasToolApi api) {
        return new ArchitectureOrienter(api).orient(new OrientationAgent(api).orient());
    }

    @Override
    public List<CentralComponentSummary> centralComponents(AtlasToolApi api, CentralComponentRanker.Scorer scorer) {
        return scorer.score(api.searchEntities("", "PACKAGE", "ada", CANDIDATE_CAP).value());
    }

    @Override
    public List<ReadingRecommendation> readingSteps(AtlasToolApi api, ReadingPhase phase) {
        List<ReadingRecommendation> out = new ArrayList<>();
        if (phase == ReadingPhase.AFTER_BOUNDARY) {
            for (Views.EntityView p : largestPackages(api)) {
                out.add(step(p, "Core Ada package - a primary unit of the Ada side.",
                        "How is the Ada side structured?", List.of("the Java/Ada boundary"),
                        "Medium - a top Ada package by size"));
            }
        } else if (phase == ReadingPhase.STATE) {
            for (Views.EntityView v : firstById(api.searchEntities("", "VARIABLE", "ada", CANDIDATE_CAP).value())) {
                out.add(step(v, "Ada package state - shared mutable state on the Ada side.",
                        "Where does the Ada side keep its state?", List.of("the core Ada packages"),
                        "Medium - package-level state"));
            }
        }
        return out;
    }

    /** Prefers an Ada package that holds state; otherwise the first Ada package by id. */
    @Override
    public Optional<ExpertQuestion> specialistQuestion(AtlasToolApi api, List<CentralComponentSummary> central) {
        Comparator<Views.EntityView> byId = Comparator.comparing(Views.EntityView::stableId);
        Optional<ExpertQuestion> aboutState = api.searchEntities("", "VARIABLE", "ada", CANDIDATE_CAP).value()
                .stream().min(byId).map(v -> question(v,
                        "The Ada side keeps package state " + v.qualifiedName() + ". Is this the intended "
                                + "system-of-record for that data, or is it a cache in front of a database?"));
        return aboutState.or(() -> api.searchEntities("", "PACKAGE", "ada", CANDIDATE_CAP).value()
                .stream().min(byId).map(p -> question(p,
                        "What is the responsibility of the Ada package " + p.qualifiedName()
                                + ", and which of its subprograms are the intended external entry points?")));
    }

    private static ExpertQuestion question(Views.EntityView about, String text) {
        return new ExpertQuestion("Ada specialist", text, List.of(about.stableId()), List.of(ref(about)),
                ExpertQuestion.BASIS_UNRESOLVED);
    }

    private static List<Views.EntityView> largestPackages(AtlasToolApi api) {
        return api.searchEntities("", "PACKAGE", "ada", CANDIDATE_CAP).value().stream()
                .sorted(Comparator.comparingInt((Views.EntityView p) ->
                                api.getMembers(p.stableId(), 1).totalMatches()).reversed()
                        .thenComparing(Views.EntityView::stableId))
                .limit(4).toList();
    }

    @Override
    public List<String> limitations() {
        return List.of(BoundaryDetector.LIMITATION);
    }

    private static void mains(AtlasToolApi api, List<EntryPointSummary> out, Set<String> buildDeclared) {
        for (Views.EntityView p : api.searchEntities("", "PROCEDURE", "ada", CANDIDATE_CAP).value()) {
            if (buildDeclared.contains(p.stableId())) {
                continue; // the build declares it outright; no need to infer it
            }
            boolean parameterless = !p.attributes().containsKey(Entity.Attributes.PARAM_TYPES);
            boolean libraryLevel = !p.qualifiedName().contains("."); // not nested in a package
            // A top-level (library-level), parameterless procedure is the GNAT main-unit
            // shape. Such a procedure has no enclosing package; a package body helper
            // would carry a dotted qualified name and is therefore excluded.
            if (parameterless && libraryLevel) {
                out.add(new EntryPointSummary(p.stableId(), p.qualifiedName(), "ada",
                        EntryPointCategory.MAIN, "Ada main procedure (inferred)", p.location(),
                        List.of(ref(p)),
                        "Medium - top-level parameterless library procedure (GNAT main-unit shape)",
                        "INFERRED"));
            }
        }
    }

    private static void tasks(AtlasToolApi api, List<EntryPointSummary> out) {
        for (Views.EntityView t : api.searchEntities("", "TASK", "ada", CANDIDATE_CAP).value()) {
            out.add(new EntryPointSummary(t.stableId(), t.qualifiedName(), "ada",
                    EntryPointCategory.TASK, "Ada task", t.location(), List.of(ref(t)),
                    "Medium - a task is a concurrent unit that runs independently", "DISCOVERED"));
        }
    }
}
