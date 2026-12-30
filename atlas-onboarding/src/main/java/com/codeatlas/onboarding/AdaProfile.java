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
import com.codeatlas.tools.FileLinks;
import com.codeatlas.tools.FileRole;
import com.codeatlas.tools.Views;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import static com.codeatlas.onboarding.JavaProfile.outsideTests;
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
        return scorer.score(outsideTests(api, "PACKAGE", "ada"));
    }

    @Override
    public List<ReadingRecommendation> readingSteps(AtlasToolApi api, ReadingPhase phase, boolean hasStart) {
        List<ReadingRecommendation> out = new ArrayList<>();
        if (phase == ReadingPhase.AFTER_BOUNDARY) {
            out.addAll(corePackages(api));
        } else if (phase == ReadingPhase.STATE) {
            for (Views.EntityView v : firstById(packageState(api))) {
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
        Optional<ExpertQuestion> aboutState = packageState(api)
                .stream().min(byId).map(v -> question(v,
                        "The Ada side keeps package state " + v.qualifiedName() + ". Is this the intended "
                                + "system-of-record for that data, or is it a cache in front of a database?"));
        return aboutState.or(() -> outsideTests(api, "PACKAGE", "ada")
                .stream().min(byId).map(p -> question(p,
                        "What is the responsibility of the Ada package " + p.qualifiedName()
                                + ", and which of its subprograms are the intended external entry points?")));
    }

    private static ExpertQuestion question(Views.EntityView about, String text) {
        return new ExpertQuestion("Ada specialist", text, List.of(about.stableId()), List.of(ref(about)),
                ExpertQuestion.BASIS_UNRESOLVED);
    }

    /** The variables of the product. Those of tests and examples say nothing about its state. */
    private static List<Views.EntityView> packageState(AtlasToolApi api) {
        return api.searchEntities("", "VARIABLE", "ada", Integer.MAX_VALUE).value().stream()
                .filter(v -> !FileRole.isTest(OnboardingText.fileOf(v)) && !FileRole.isExample(OnboardingText.fileOf(v)))
                .limit(CANDIDATE_CAP).toList();
    }

    /** Four packages: first those that most tests and examples use, then the largest. */
    private static List<ReadingRecommendation> corePackages(AtlasToolApi api) {
        List<Views.EntityView> packages = outsideTests(api, "PACKAGE", "ada");
        Map<String, Set<String>> outside = outsideUsers(api, packages);
        Map<String, Integer> sizes = new HashMap<>();
        packages.forEach(p -> sizes.put(p.stableId(), api.getMembers(p.stableId(), 1).totalMatches()));
        return packages.stream()
                .sorted(Comparator.comparingInt((Views.EntityView p) -> -outside.getOrDefault(p.stableId(), Set.of()).size())
                        .thenComparingInt(p -> -sizes.get(p.stableId())).thenComparing(Views.EntityView::stableId))
                .limit(RankingWeights.ADA_PACKAGES).map(p -> {
                    Set<String> users = outside.get(p.stableId());
                    return step(p, users == null ? "Core Ada package - a primary unit of the Ada side."
                                    : "Front door - " + OnboardingText.usedBy(users) + ".",
                            "How is the Ada side structured?", List.of("the Java/Ada boundary"),
                            users == null ? "Medium - a top Ada package by size"
                                    : "Medium - ranked by exact links from tests and examples");
                }).toList();
    }

    /** For each package that has a file of its own, the test and example files that use this file. */
    private static Map<String, Set<String>> outsideUsers(AtlasToolApi api, List<Views.EntityView> packages) {
        Map<String, Views.EntityView> packageOfFile = new HashMap<>();
        // The outermost package of a file has the shortest name.
        packages.forEach(p -> packageOfFile.merge(OnboardingText.fileOf(p), p,
                (a, b) -> a.qualifiedName().length() <= b.qualifiedName().length() ? a : b));
        Map<String, Set<String>> users = new HashMap<>();
        for (FileLinks.Link l : api.getFileLinks().value().all()) {
            if (packageOfFile.containsKey(l.to()) && (FileRole.isTest(l.from()) || FileRole.isExample(l.from()))) {
                users.computeIfAbsent(packageOfFile.get(l.to()).stableId(), k -> new TreeSet<>()).add(l.from());
            }
        }
        return users;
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
            if (parameterless && libraryLevel && isMainUnitOfItsFile(api, p)) {
                out.add(new EntryPointSummary(p.stableId(), p.qualifiedName(), "ada",
                        EntryPointCategory.MAIN, "Ada main procedure (inferred)", p.location(),
                        List.of(ref(p)),
                        "Medium - top-level parameterless library procedure (GNAT main-unit shape)",
                        "INFERRED"));
            }
        }
    }

    /**
     * A program has a body file of its own, and the procedure is the first unit in it. A procedure
     * inside another unit can have a name without a dot too, and so can a one-line instance of a
     * generic procedure. Neither can start a program.
     */
    private static boolean isMainUnitOfItsFile(AtlasToolApi api, Views.EntityView p) {
        String file = OnboardingText.fileOf(p.attributes()
                .getOrDefault(Entity.Attributes.BODY_LOCATION, p.location()));
        return file.toLowerCase(Locale.ROOT).endsWith(".adb")
                && Integer.parseInt(p.attributes().getOrDefault(Entity.Attributes.LINES_OF_CODE, "0")) > 1
                && api.getDeclarations(file).value().stream().findFirst()
                .filter(first -> first.stableId().equals(p.stableId())).isPresent();
    }

    private static void tasks(AtlasToolApi api, List<EntryPointSummary> out) {
        for (Views.EntityView t : api.searchEntities("", "TASK", "ada", CANDIDATE_CAP).value()) {
            out.add(new EntryPointSummary(t.stableId(), t.qualifiedName(), "ada",
                    EntryPointCategory.TASK, "Ada task", t.location(), List.of(ref(t)),
                    "Medium - a task is a concurrent unit that runs independently", "DISCOVERED"));
        }
    }
}
