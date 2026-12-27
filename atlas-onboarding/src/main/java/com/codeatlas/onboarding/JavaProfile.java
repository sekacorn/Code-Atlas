package com.codeatlas.onboarding;

import com.codeatlas.model.Entity;
import com.codeatlas.onboarding.model.EntryPointCategory;
import com.codeatlas.onboarding.model.EntryPointSummary;
import com.codeatlas.onboarding.model.EvidenceRef;
import com.codeatlas.onboarding.model.SystemInventory;
import com.codeatlas.tools.AtlasToolApi;
import com.codeatlas.tools.Views;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static com.codeatlas.onboarding.OnboardingText.CANDIDATE_CAP;
import static com.codeatlas.onboarding.OnboardingText.ref;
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
