package com.codeatlas.onboarding;

import com.codeatlas.model.Entity;
import com.codeatlas.onboarding.model.EntryPointCategory;
import com.codeatlas.onboarding.model.EntryPointSummary;
import com.codeatlas.onboarding.model.SystemInventory;
import com.codeatlas.tools.AtlasToolApi;
import com.codeatlas.tools.Views;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static com.codeatlas.onboarding.OnboardingText.CANDIDATE_CAP;
import static com.codeatlas.onboarding.OnboardingText.ref;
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
