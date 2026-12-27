package com.codeatlas.onboarding;

import com.codeatlas.onboarding.model.SystemInventory;
import com.codeatlas.tools.AtlasToolApi;
import com.codeatlas.tools.Views;

import java.util.ArrayList;
import java.util.List;

import static com.codeatlas.onboarding.OnboardingText.CANDIDATE_CAP;

/**
 * Stage 3: an inventory of what the repository contains - counts plus a few
 * representative examples per category, so a new developer sees both scale and
 * specifics. Every count is a real total (not the capped example list).
 */
final class SystemInventoryBuilder {

    private final AtlasToolApi api;

    SystemInventoryBuilder(AtlasToolApi api) {
        this.api = api;
    }

    SystemInventory build() {
        List<SystemInventory.Category> categories = new ArrayList<>();
        categories.add(category(api, "Build modules", null, "MODULE"));
        for (LanguageProfile profile : LanguageProfiles.ALL) {
            categories.addAll(profile.inventory(api));
        }
        categories.add(category(api, "Database tables", null, "DATABASE_OBJECT"));
        categories.add(category(api, "Data sources & sinks", null, "DATA_SOURCE", "DATA_SINK"));
        categories.add(category(api, "Configuration files", null, "CONFIGURATION"));
        categories.add(new SystemInventory.Category("Unresolved references",
                api.getUnresolvedReferences(1).totalMatches(),
                api.getUnresolvedReferences(5).value().stream()
                        .map(u -> u.fromId() + " -> " + u.targetName()).sorted().limit(5).toList()));
        return new SystemInventory(List.copyOf(categories));
    }

    /** One inventory line over one or more entity kinds; a null language means every language. */
    static SystemInventory.Category category(AtlasToolApi api, String label, String language, String... kinds) {
        int count = 0;
        List<String> names = new ArrayList<>();
        for (String kind : kinds) {
            var r = api.searchEntities("", kind, language, CANDIDATE_CAP);
            count += r.totalMatches();
            r.value().forEach(e -> names.add(e.qualifiedName()));
        }
        return new SystemInventory.Category(label, count,
                names.stream().distinct().sorted().limit(5).toList());
    }
}
