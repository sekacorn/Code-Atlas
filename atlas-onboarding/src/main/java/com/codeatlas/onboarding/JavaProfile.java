package com.codeatlas.onboarding;

import com.codeatlas.agents.OrientationAgent;
import com.codeatlas.model.Entity;
import com.codeatlas.onboarding.model.ArchitectureOrientation;
import com.codeatlas.onboarding.model.CentralComponentSummary;
import com.codeatlas.onboarding.model.EntryPointCategory;
import com.codeatlas.onboarding.model.EntryPointSummary;
import com.codeatlas.onboarding.model.EvidenceRef;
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

/** Java: packages and types, {@code main(String[])} methods and REST endpoints. */
final class JavaProfile implements LanguageProfile {

    @Override
    public String language() {
        return "java";
    }

    @Override
    public String displayName() {
        return "Java";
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
        return ScanHealthAssessor.typedLanguage(api, "java");
    }

    @Override
    public List<SystemInventory.Category> inventory(AtlasToolApi api) {
        return List.of(
                category(api, "Java packages", "java", "PACKAGE"),
                category(api, "Java classes & interfaces", "java", "CLASS", "INTERFACE", "RECORD", "ENUM"),
                category(api, "REST endpoints", null, "ENDPOINT"));
    }

    @Override
    public List<EntryPointSummary> entryPoints(AtlasToolApi api, Set<String> buildDeclared) {
        List<EntryPointSummary> out = new ArrayList<>();
        mains(api, out);
        endpoints(api, out);
        return out;
    }

    @Override
    public ArchitectureOrientation architecture(AtlasToolApi api) {
        return new ArchitectureOrienter(api).orient(new OrientationAgent(api).orient());
    }

    @Override
    public List<CentralComponentSummary> centralComponents(AtlasToolApi api, CentralComponentRanker.Scorer scorer) {
        List<Views.EntityView> out = new ArrayList<>();
        for (String kind : List.of("CLASS", "INTERFACE", "RECORD", "ENUM")) {
            out.addAll(api.searchEntities("", kind, "java", CANDIDATE_CAP).value());
        }
        return scorer.score(out);
    }

    @Override
    public List<ReadingRecommendation> readingSteps(AtlasToolApi api, ReadingPhase phase) {
        List<ReadingRecommendation> out = new ArrayList<>();
        if (phase != ReadingPhase.BEFORE_BOUNDARY) {
            return out;
        }
        for (Views.EntityView i : firstById(api.searchEntities("", "INTERFACE", "java", CANDIDATE_CAP).value())) {
            out.add(step(i, "Public interface - a contract that decouples callers from implementations.",
                    "What contracts do components depend on?", List.of(), "Medium - a declared interface"));
        }
        for (Views.EntityView c : byRole(api, "controller")) {
            out.add(step(c, "Controller / input handler - receives external requests and starts the primary flow.",
                    "How does an external request enter the system?", List.of("the application entry points"),
                    "High - role=controller"));
        }
        for (Views.EntityView s : byRole(api, "service")) {
            out.add(step(s, "Service / orchestration - the business logic the controller drives.",
                    "Where is the core processing performed?", List.of("the controller/entry point"),
                    "High - role=service"));
        }
        return out;
    }

    /** Asked only when there is a central Java component. */
    @Override
    public Optional<ExpertQuestion> specialistQuestion(AtlasToolApi api, List<CentralComponentSummary> central) {
        return central.stream().filter(c -> c.language().equals("java")).findFirst().map(c ->
                new ExpertQuestion("Java specialist",
                        "Code Atlas ranks " + c.displayName() + " as central (" + c.scoreBasis()
                                + " - resolved counts). Is it accessed concurrently, and what is the safe "
                                + "way to change it?",
                        List.of(c.stableId()), List.of(EvidenceRef.of(c.stableId())),
                        ExpertQuestion.BASIS_CONFIRMED));
    }

    private static List<Views.EntityView> byRole(AtlasToolApi api, String role) {
        return api.searchEntities("", "CLASS", "java", CANDIDATE_CAP).value().stream()
                .filter(c -> role.equals(c.attributes().get(Entity.Attributes.ROLE)))
                .sorted(Comparator.comparing(Views.EntityView::stableId)).toList();
    }

    @Override
    public List<String> limitations() {
        return List.of(BoundaryDetector.LIMITATION);
    }

    private static void mains(AtlasToolApi api, List<EntryPointSummary> out) {
        for (Views.EntityView m : api.searchEntities("main", "METHOD", "java", CANDIDATE_CAP).value()) {
            String sig = m.attributes().getOrDefault(Entity.Attributes.SIGNATURE, "");
            // Structural marker: the JVM entry signature, not merely the name "main".
            if (m.name().equals("main") && sig.startsWith("main(") && sig.contains("String")) {
                out.add(new EntryPointSummary(m.stableId(), m.qualifiedName(), "java",
                        EntryPointCategory.MAIN, "Java main method", m.location(), List.of(ref(m)),
                        "High - JVM main(String[]) signature", "DISCOVERED"));
            }
        }
    }

    private static void endpoints(AtlasToolApi api, List<EntryPointSummary> out) {
        for (Views.EntityView e : api.searchEntities("", "ENDPOINT", null, CANDIDATE_CAP).value()) {
            List<EvidenceRef> evidence = new ArrayList<>();
            evidence.add(ref(e));
            api.getCallees(e.stableId(), 5).value().stream()
                    .filter(n -> n.edge().kind().equals("INVOKES"))
                    .findFirst()
                    .ifPresent(h -> evidence.add(new EvidenceRef(h.entity().stableId(), h.edge().evidence())));
            boolean pathUnresolved = Boolean.parseBoolean(
                    e.attributes().getOrDefault(Entity.Attributes.HTTP_PATH_UNRESOLVED, "false"));
            out.add(new EntryPointSummary(e.stableId(), e.name(), "java", EntryPointCategory.ENDPOINT,
                    "REST endpoint" + (pathUnresolved ? " (path not statically resolvable)" : ""),
                    e.location(), evidence, "High - HTTP-verb mapping annotation", "DISCOVERED"));
        }
    }
}
