package com.codeatlas.onboarding;

import com.codeatlas.model.EntityKind;
import com.codeatlas.onboarding.model.ArchitectureOrientation;
import com.codeatlas.onboarding.model.CentralComponentSummary;
import com.codeatlas.onboarding.model.EntryPointSummary;
import com.codeatlas.onboarding.model.ExpertQuestion;
import com.codeatlas.onboarding.model.ReadingRecommendation;
import com.codeatlas.onboarding.model.SystemInventory;
import com.codeatlas.tools.AtlasToolApi;
import com.codeatlas.tools.Views;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/** Python: files and packages. Only builds with the optional Python parser fill in their content. */
final class PythonProfile implements LanguageProfile {

    @Override
    public String language() {
        return "python";
    }

    @Override
    public String displayName() {
        return "Python";
    }

    /** Only when no other described language has as many files, so a Java or Ada report stays as it is. */
    @Override
    public boolean describes(Map<String, Integer> filesByLanguage) {
        int python = filesByLanguage.getOrDefault("python", 0);
        return python > filesByLanguage.getOrDefault("java", 0) && python > filesByLanguage.getOrDefault("ada", 0);
    }

    @Override
    public boolean separatesFileRoles() {
        return true;
    }

    @Override
    public LanguageHealth health(AtlasToolApi api) {
        int found = PythonCode.search(api, EntityKind.FILE).size();
        int analyzed = PythonCode.search(api, EntityKind.NAMESPACE).size(); // the parser adds one for each file
        String note;
        if (analyzed == 0) {
            note = "Python was not analyzed: none of the " + found + " Python file(s) was parsed. The default "
                    + "build of Code Atlas has no Python parser. Build it with -Ptreesitter, then scan again.";
        } else {
            note = "Python code usually does not name the type of an object, so many calls cannot be linked. "
                    + "A low rate is normal and does not make the scan poor.";
            if (analyzed < found) {
                note += " " + (found - analyzed) + " of " + found + " Python file(s) were not analyzed.";
            }
        }
        return new LanguageHealth(found, analyzed, 0, note);
    }

    @Override
    public List<SystemInventory.Category> inventory(AtlasToolApi api) {
        PythonCode code = new PythonCode(api);
        return List.of(
                line("Python packages", code.packages().stream().map(PythonCode::importName).toList()),
                line("Python source files", code.files(role -> role == FileRole.SOURCE)),
                line("Python classes in source files", names(api, EntityKind.CLASS)),
                line("Python functions & methods in source files",
                        names(api, EntityKind.FUNCTION, EntityKind.METHOD)),
                line("Python test files", code.files(role -> role == FileRole.TEST)),
                line("Python docs, example and tooling files",
                        code.files(role -> role != FileRole.SOURCE && role != FileRole.TEST)));
    }

    @Override
    public List<EntryPointSummary> entryPoints(AtlasToolApi api, Set<String> buildDeclared) {
        return new PythonEntryPoints(api).find();
    }

    @Override
    public ArchitectureOrientation architecture(AtlasToolApi api) {
        PythonCode code = new PythonCode(api);
        List<String> modules = code.packages().stream().limit(8)
                .map(p -> PythonCode.importName(p) + " contains " + code.sourceFilesIn(p) + " source file(s)")
                .toList();
        return new ArchitectureOrientation(modules, List.of(), List.of(), List.of(), List.of(), List.of());
    }

    @Override
    public List<Views.EntityView> rankingCandidates(AtlasToolApi api) {
        return List.of();
    }

    @Override
    public List<ReadingRecommendation> readingSteps(AtlasToolApi api, ReadingPhase phase) {
        return List.of();
    }

    @Override
    public Optional<ExpertQuestion> specialistQuestion(AtlasToolApi api, List<CentralComponentSummary> central) {
        return Optional.empty();
    }

    @Override
    public List<String> limitations() {
        return List.of(
                "Console scripts were not read: commands that pyproject.toml, setup.cfg or setup.py declare are "
                        + "not listed as entry points.",
                "The role of a Python file (source, test, docs, example or tooling) comes from its path. A source "
                        + "folder with a name such as 'tests' or 'tools' gets the wrong role.");
    }

    private static List<String> names(AtlasToolApi api, EntityKind... kinds) {
        Predicate<Views.EntityView> inSource = e -> FileRole.of(OnboardingText.fileOf(e)) == FileRole.SOURCE;
        return List.of(kinds).stream().flatMap(k -> PythonCode.search(api, k).stream()).filter(inSource)
                .map(Views.EntityView::qualifiedName).toList();
    }

    private static SystemInventory.Category line(String label, List<String> names) {
        return new SystemInventory.Category(label, names.size(),
                names.stream().distinct().sorted().limit(5).toList());
    }
}
