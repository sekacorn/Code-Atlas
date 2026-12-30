package com.codeatlas.onboarding;

import com.codeatlas.model.Entity;
import com.codeatlas.onboarding.model.BoundarySummary;
import com.codeatlas.onboarding.model.EntryPointSummary;
import com.codeatlas.onboarding.model.EvidenceRef;
import com.codeatlas.onboarding.model.ReadingRecommendation;
import com.codeatlas.tools.AtlasToolApi;
import com.codeatlas.tools.FileRole;
import com.codeatlas.tools.Views;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static com.codeatlas.onboarding.OnboardingText.CANDIDATE_CAP;

/**
 * Stage 10: a deterministic suggested reading order, adapted to the evidence
 * actually present. The template runs build files -> main methods -> controllers -> main
 * types -> other interfaces and services -> the Java/Ada boundary -> core Ada packages
 * -> persistence/state -> output -> examples -> benchmarks -> tests. Each recommendation states why it matters
 * and what question it answers; nothing is recommended twice. A Java project with no entry point
 * of its own, such as a library, begins with its front doors.
 */
final class ReadingOrderPlanner {

    private static final Set<String> BUILD_FILES = Set.of("pom.xml", "build.gradle", "build.gradle.kts",
            "settings.gradle", "build.xml", "makefile", "cmakelists.txt");
    private static final int MAX_EXAMPLES = 4;

    private final AtlasToolApi api;
    private final List<LanguageProfile> active;

    ReadingOrderPlanner(AtlasToolApi api, List<LanguageProfile> active) {
        this.api = api;
        this.active = active;
    }

    List<ReadingRecommendation> plan(List<EntryPointSummary> entryPoints, List<BoundarySummary> boundaries) {
        List<ReadingRecommendation> out = new ArrayList<>();
        Set<String> seen = new TreeSet<>();
        boolean hasStart = entryPoints.stream().anyMatch(EntryPointFinder::isInProduct);

        // Python chooses its own project file, start and tests, because it knows the role of each file.
        boolean sourceOnly = LanguageProfiles.separateFileRoles(active);
        List<String> ownStart = active.stream().filter(LanguageProfile::separatesFileRoles)
                .map(LanguageProfile::language).toList();

        // 1. Build / project definitions.
        for (Views.EntityView f : sourceOnly ? List.<Views.EntityView>of() : buildFiles()) {
            add(out, seen, f.stableId(), f.qualifiedName(),
                    "Build/project definition - shows modules, dependencies and how the system is assembled.",
                    "How is the system built and what are its dependencies?", List.of(),
                    List.of(OnboardingText.ref(f)), "High - a build/project file");
        }
        // 2. Application entry points. Endpoints follow as one step for each controller.
        Map<String, List<EntryPointSummary>> endpointsOf = new TreeMap<>();
        for (EntryPointSummary e : entryPoints) {
            if (ownStart.contains(e.language()) || !EntryPointFinder.isInProduct(e)) {
                continue;
            }
            Optional<String> controller = JavaProfile.controllerOf(api, e);
            if (controller.isPresent()) {
                endpointsOf.computeIfAbsent(controller.get(), k -> new ArrayList<>()).add(e);
                continue;
            }
            add(out, seen, e.stableId(), e.displayName(),
                    "Application entry point (" + e.type() + ") - where execution begins.",
                    "How is the system started / invoked?", buildFilePrereq(),
                    e.evidence(), e.confidence());
        }
        endpointsOf.entrySet().stream()
                .sorted(Comparator.comparingInt((Map.Entry<String, List<EntryPointSummary>> c) -> -c.getValue().size())
                        .thenComparing(Map.Entry::getKey))
                .forEach(c -> addController(out, seen, c.getKey(), c.getValue()));
        // 3. Contracts and core code of each language.
        addLanguageSteps(out, seen, ReadingPhase.BEFORE_BOUNDARY, hasStart);
        // 4. Java/Ada boundary components.
        for (BoundarySummary b : boundaries) {
            add(out, seen, b.javaSideId(), b.javaSideLabel(),
                    "Java/Ada boundary (" + b.type() + ") - where control/data crosses to the Ada side.",
                    "How do the Java and Ada sides interact?", List.of("the service layer"),
                    b.evidence(), b.confidence());
            if (!b.adaSideId().isEmpty()) {
                add(out, seen, b.adaSideId(), b.adaSideLabel(),
                        "Ada counterpart of the boundary - the far side of the integration.",
                        "What does the Ada side do when called across the boundary?",
                        List.of("the Java boundary adapter"), b.evidence(), b.confidence());
            }
        }
        // 5. Core code on the far side of the boundary.
        addLanguageSteps(out, seen, ReadingPhase.AFTER_BOUNDARY, hasStart);
        // 6. State & persistence.
        for (Views.EntityView t : firstById(inSource(sourceOnly, "DATABASE_OBJECT"))) {
            add(out, seen, t.stableId(), t.name(),
                    "Data store - a table the system reads/writes.",
                    "Where is state persisted?", List.of("the service/repository layer"),
                    List.of(OnboardingText.ref(t)), "High - a mapped table");
        }
        addLanguageSteps(out, seen, ReadingPhase.STATE, hasStart);
        // 7. Output / reporting.
        for (Views.EntityView s : firstById(inSource(sourceOnly, "DATA_SINK"))) {
            add(out, seen, s.stableId(), s.name(),
                    "Output sink - where results leave the system.",
                    "Where do results go?", List.of("the processing layer"),
                    List.of(OnboardingText.ref(s)), "Medium - a detected output sink");
        }
        // 8. Programs in examples and benchmarks.
        entryPoints.stream().filter(e -> EntryPointFinder.isIn(JavaSideCode.Kind.EXAMPLE, e)).limit(MAX_EXAMPLES).forEach(e ->
                add(out, seen, e.stableId(), e.displayName(), "Example (" + e.type() + ") - shows how the code is used.",
                        "How do other programs use this code?", List.of(), e.evidence(), e.confidence()));
        entryPoints.stream().filter(e -> EntryPointFinder.isIn(JavaSideCode.Kind.BENCHMARK, e)).limit(MAX_EXAMPLES).forEach(e ->
                add(out, seen, e.stableId(), e.displayName(), "Benchmark (" + e.type() + ") - measures the speed of the code.",
                        "How fast is this code?", List.of(), e.evidence(), e.confidence()));
        // 9. Tests for the primary flow.
        addLanguageSteps(out, seen, ReadingPhase.TESTS, hasStart);
        for (Views.EntityView f : sourceOnly ? List.<Views.EntityView>of() : testFiles(entryPoints)) {
            add(out, seen, f.stableId(), f.qualifiedName(),
                    "Test for the primary flow - an executable specification of expected behavior.",
                    "How is the primary flow expected to behave?", List.of("the primary flow components"),
                    List.of(OnboardingText.ref(f)), "Medium - a test file");
        }
        return List.copyOf(out);
    }

    // ---- helpers ----

    /** One step for a controller, whose reason names at most three of its endpoints. */
    private void addController(List<ReadingRecommendation> out, Set<String> seen, String id,
                               List<EntryPointSummary> endpoints) {
        Views.EntityView controller = api.getEntity(id).value().orElseThrow();
        List<String> names = endpoints.stream().filter(e -> api.getEntity(e.stableId()).value()
                        .filter(v -> "true".equals(v.attributes().get(Entity.Attributes.HTTP_PATH_UNRESOLVED))).isEmpty())
                .map(EntryPointSummary::displayName).toList();
        int unread = endpoints.size() - names.size();
        String listed = String.join(", ", names.stream().limit(3).toList())
                + (names.size() > 3 ? " and " + (names.size() - 3) + " more" : "");
        String unreadText = unread == 0 ? "" : unread + " with a path that the scan could not read";
        List<EvidenceRef> evidence = new ArrayList<>(List.of(OnboardingText.ref(controller)));
        endpoints.stream().limit(MAX_EXAMPLES).forEach(e -> evidence.add(e.evidence().get(0)));
        add(out, seen, id, controller.qualifiedName(), "Controller - handles " + endpoints.size() + " REST endpoint"
                        + (endpoints.size() == 1 ? "" : "s") + ": " + listed
                        + (listed.isEmpty() || unread == 0 ? "" : ", and ") + unreadText + ".",
                "How does an external request enter the system?", buildFilePrereq(), evidence,
                "High - HTTP-verb mapping annotation");
    }

    private static void add(List<ReadingRecommendation> out, Set<String> seen, String id, String name,
                            String reason, String question, List<String> prereqs,
                            List<EvidenceRef> evidence, String confidence) {
        if (id == null || id.isEmpty() || !seen.add(id)) {
            return;
        }
        out.add(new ReadingRecommendation(out.size() + 1, id, name, reason, question,
                prereqs, evidence, confidence));
    }

    private void addLanguageSteps(List<ReadingRecommendation> out, Set<String> seen, ReadingPhase phase,
                                  boolean hasStart) {
        for (LanguageProfile profile : active) {
            for (ReadingRecommendation r : profile.readingSteps(api, phase, hasStart)) {
                add(out, seen, r.targetId(), r.displayName(), r.reason(), r.questionAnswered(),
                        r.prerequisites(), r.evidence(), r.confidence());
            }
        }
    }

    private List<Views.EntityView> inSource(boolean sourceOnly, String kind) {
        return api.searchEntities("", kind, null, CANDIDATE_CAP).value().stream()
                .filter(e -> !sourceOnly || FileRole.of(OnboardingText.fileOf(e)) == FileRole.SOURCE).toList();
    }

    private List<Views.EntityView> buildFiles() {
        return api.searchEntities("", "FILE", null, CANDIDATE_CAP).value().stream()
                .filter(f -> BUILD_FILES.contains(f.name().toLowerCase(Locale.ROOT))
                        || f.name().toLowerCase(Locale.ROOT).endsWith(".gpr"))
                .sorted(Comparator.comparing(Views.EntityView::qualifiedName)).toList();
    }

    /** At most four test files. Those that a developer can start come first. */
    private List<Views.EntityView> testFiles(List<EntryPointSummary> entryPoints) {
        Set<String> started = entryPoints.stream().filter(e -> EntryPointFinder.isIn(JavaSideCode.Kind.TEST, e))
                .map(e -> OnboardingText.fileOf(e.location())).collect(Collectors.toSet());
        return api.searchEntities("", "FILE", null, CANDIDATE_CAP).value().stream()
                .filter(f -> {
                    String p = f.qualifiedName().toLowerCase(Locale.ROOT);
                    String n = f.name().toLowerCase(Locale.ROOT);
                    return started.contains(f.qualifiedName()) || p.contains("/test/") || p.contains("\\test\\")
                            || n.endsWith("test.java") || n.endsWith("tests.java") || n.contains("_test");
                })
                .sorted(Comparator.comparing((Views.EntityView f) -> !started.contains(f.qualifiedName()))
                        .thenComparing(Views.EntityView::qualifiedName)).limit(4).toList();
    }

    /** One step about one entity, which is also its evidence. The planner sets the number. */
    static ReadingRecommendation step(Views.EntityView e, String reason, String question,
                                      List<String> prereqs, String confidence) {
        return new ReadingRecommendation(0, e.stableId(), e.qualifiedName(), reason, question, prereqs,
                List.of(OnboardingText.ref(e)), confidence);
    }

    /** At most six entities, in stable-id order. */
    static List<Views.EntityView> firstById(List<Views.EntityView> in) {
        return in.stream().sorted(Comparator.comparing(Views.EntityView::stableId)).limit(6).toList();
    }

    private static List<String> buildFilePrereq() {
        return List.of("the build/project files");
    }
}
