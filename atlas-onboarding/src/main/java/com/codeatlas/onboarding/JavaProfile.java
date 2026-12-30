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
import com.codeatlas.tools.FileRole;
import com.codeatlas.tools.Views;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import static com.codeatlas.onboarding.OnboardingText.CANDIDATE_CAP;
import static com.codeatlas.onboarding.OnboardingText.ref;
import static com.codeatlas.onboarding.ReadingOrderPlanner.firstById;
import static com.codeatlas.onboarding.ReadingOrderPlanner.step;
import static com.codeatlas.onboarding.SystemInventoryBuilder.category;

/** Java: packages and types, {@code main(String[])} methods and REST endpoints. */
final class JavaProfile implements LanguageProfile {

    /** The question of the first steps begins with this text when only examples, benchmarks and tests have an entry point, or nothing. */
    static final String NO_START = "Code Atlas found no start in this project. ";
    private static final String MAIN_TYPES = "What are the main types, and who uses them?";

    static final List<String> TYPE_KINDS = List.of("CLASS", "INTERFACE", "RECORD", "ENUM");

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
        for (String kind : TYPE_KINDS) {
            out.addAll(outsideTests(api, kind, "java"));
        }
        return scorer.score(out);
    }

    @Override
    public List<ReadingRecommendation> readingSteps(AtlasToolApi api, ReadingPhase phase, boolean hasStart) {
        List<ReadingRecommendation> out = new ArrayList<>();
        if (phase != ReadingPhase.BEFORE_BOUNDARY) {
            return out;
        }
        JavaSideCode sideCode = new JavaSideCode(api);
        List<JavaRanking.MainType> types = new JavaRanking(api, sideCode).mainTypes(alreadyRead(api),
                hasStart ? 1 : RankingWeights.FIRST_DOORS_WITHOUT_START);
        // Only the first types say that there is no start: the front doors, or all types when there is no front door.
        boolean noDoor = types.stream().allMatch(t -> t.usedBy() == null);
        boolean first = !hasStart;
        for (JavaRanking.MainType t : types) {
            first &= noDoor || t.usedBy() != null;
            out.add(mainType(t, hasStart, first));
        }
        for (Views.EntityView i : firstById(inSource(sideCode, outsideTests(api, "INTERFACE", "java")))) {
            out.add(step(i, "Public interface - a contract that decouples callers from implementations.",
                    "What contracts do components depend on?", List.of(), "Medium - a declared interface"));
        }
        for (Views.EntityView c : inSource(sideCode, byRole(api, "controller"))) {
            out.add(step(c, "Controller / input handler - receives external requests and starts the primary flow.",
                    "How does an external request enter the system?", List.of("the application entry points"),
                    "High - role=controller"));
        }
        for (Views.EntityView s : inSource(sideCode, byRole(api, "service"))) {
            out.add(step(s, "Service / orchestration - the business logic the controller drives.",
                    "Where is the core processing performed?", List.of("the controller/entry point"),
                    "High - role=service"));
        }
        return out;
    }

    private static List<Views.EntityView> inSource(JavaSideCode sideCode, List<Views.EntityView> types) {
        return types.stream().filter(t -> sideCode.isSource(OnboardingText.fileOf(t))).toList();
    }

    /** @param first whether the step must say that the project has no start */
    private static ReadingRecommendation mainType(JavaRanking.MainType t, boolean hasStart, boolean first) {
        String what = t.usedBy() != null ? "Front door - " + t.usedBy() + ";"
                : "service".equals(t.type().attributes().get(Entity.Attributes.ROLE))
                ? "Service / orchestration - the business logic the controller drives;"
                : t.type().kind().equals("INTERFACE")
                ? "Public interface - a contract that decouples callers from implementations;" : "Main type -";
        return step(t.type(), what + " used by " + t.usedBySource() + " source file(s), uses " + t.uses() + ".",
                first ? NO_START + (t.usedBy() != null ? "Which classes do its users meet first?" : MAIN_TYPES) : MAIN_TYPES,
                List.of(hasStart ? "the application entry points" : "the build/project files"),
                "Medium - ranked by exact links between files, complexity and use in tests and examples");
    }

    /** The types that the steps before the main types show: controllers and the types with a main method. */
    private static Set<String> alreadyRead(AtlasToolApi api) {
        Set<String> ids = new TreeSet<>();
        byRole(api, "controller").forEach(c -> ids.add(c.stableId()));
        List<EntryPointSummary> starts = new ArrayList<>();
        mains(api, starts);
        starts.forEach(m -> ids.add(typeIdOf(m.stableId())));
        starts.clear();
        endpoints(api, starts);
        starts.forEach(e -> controllerOf(api, e).ifPresent(ids::add));
        return ids;
    }

    /** The id of the type that handles an endpoint; empty for other entry points or an unknown handler. */
    static Optional<String> controllerOf(AtlasToolApi api, EntryPointSummary e) {
        // The handler of an endpoint is its second evidence.
        return e.category() != EntryPointCategory.ENDPOINT || e.evidence().size() < 2 ? Optional.empty()
                : Optional.of(typeIdOf(e.evidence().get(1).stableId())).filter(id -> api.getEntity(id).value().isPresent());
    }

    /** {@code java:method:shop.Cart#total()} is a member of {@code java:type:shop.Cart}. */
    private static String typeIdOf(String memberId) {
        return memberId.replaceFirst("^java:\\w+:", "java:type:").replaceFirst("#.*", "");
    }

    static List<Views.EntityView> outsideTests(AtlasToolApi api, String kind, String language) {
        return api.searchEntities("", kind, language, Integer.MAX_VALUE).value().stream()
                .filter(e -> !FileRole.isTest(OnboardingText.fileOf(e))).limit(CANDIDATE_CAP).toList();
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
        return outsideTests(api, "CLASS", "java").stream()
                .filter(c -> role.equals(c.attributes().get(Entity.Attributes.ROLE)))
                .sorted(Comparator.comparing(Views.EntityView::stableId)).toList();
    }

    @Override
    public List<String> limitations() {
        return List.of(BoundaryDetector.LIMITATION);
    }

    static void mains(AtlasToolApi api, List<EntryPointSummary> out) {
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
