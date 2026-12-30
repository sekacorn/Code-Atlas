package com.codeatlas.onboarding;

import com.codeatlas.model.EntityKind;
import com.codeatlas.onboarding.model.ArchitectureOrientation;
import com.codeatlas.onboarding.model.CentralComponentSummary;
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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

/** Python: files and packages. Only builds with the optional Python parser fill in their content. */
final class PythonProfile implements LanguageProfile {

    /** The first one in the root folder is the project file. */
    private static final List<String> PROJECT_FILES =
            List.of("pyproject.toml", "setup.py", "setup.cfg", "requirements.txt");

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
    public ProjectDescription project(AtlasToolApi api) {
        return new PythonProject(api).describe();
    }

    @Override
    public LanguageHealth health(AtlasToolApi api) {
        int found = PythonCode.search(api, EntityKind.FILE).size();
        int analyzed = PythonCode.search(api, EntityKind.NAMESPACE).size(); // the parser adds one for each file
        String note;
        if (analyzed == 0) {
            note = "Python was not analyzed: none of the " + found + " Python file(s) was parsed. This "
                    + "edition of Code Atlas has no Python parser. Use the download with 'with-python' in its "
                    + "name, or build the source with -Ptreesitter. Then run "
                    + "'atlas onboard' with --scan.";
        } else {
            note = "Python code usually does not name the type of an object, so many calls cannot be linked. "
                    + "A low rate is normal and does not make the scan poor.";
            if (analyzed < found) {
                note += " " + (found - analyzed) + " of " + found + " Python file(s) were not analyzed.";
            }
        }
        return new LanguageHealth(found, analyzed, note, "");
    }

    @Override
    public String whyUnlinked() {
        return "A low rate is normal for Python, because its code usually does not name the type of an object.";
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
        PythonRanking ranking = new PythonRanking(api);
        List<String> connected = ranking.ranked().stream().limit(5)
                .map(f -> f + " - " + ranking.basis(f)).toList();
        return new ArchitectureOrientation(modules, List.of(), connected, List.of(), List.of(), List.of());
    }

    @Override
    public List<CentralComponentSummary> centralComponents(AtlasToolApi api, CentralComponentRanker.Scorer scorer) {
        PythonRanking ranking = new PythonRanking(api);
        return ranking.ranked().stream().map(f -> new CentralComponentSummary("file:" + f, f, "python",
                ranking.defines(f), List.of(), List.of(), firstEight(ranking.importersOf(f)),
                firstEight(ranking.importsOf(f)), firstEight(ranking.importsOf(f)),
                firstEight(ranking.importersOf(f)), List.of(), List.of(), List.of(), ranking.complexity(f),
                (int) Math.round(ranking.score(f)), ranking.basis(f), List.of(new EvidenceRef("file:" + f, f)),
                List.of("Only imports between source files count. Imports that code builds at run time are not seen.")))
                .toList();
    }

    /** The project file, the package file, the core files, then the command-line file. */
    @Override
    public List<ReadingRecommendation> readingSteps(AtlasToolApi api, ReadingPhase phase, boolean hasStart) {
        if (phase != ReadingPhase.BEFORE_BOUNDARY && phase != ReadingPhase.TESTS) {
            return List.of();
        }
        PythonRanking ranking = new PythonRanking(api);
        List<ReadingRecommendation> out = new ArrayList<>();
        Set<String> rootFiles = new TreeSet<>();
        api.searchEntities("", "FILE", null, Integer.MAX_VALUE).value().forEach(f -> rootFiles.add(f.qualifiedName()));
        PROJECT_FILES.stream().filter(rootFiles::contains).findFirst().ifPresent(f -> out.add(step(f,
                "Project file - shows the dependencies and how the project is built.",
                "What does the project depend on?", "High - the project file in the root folder")));
        ranking.packageFile().ifPresent(f -> out.add(step(f,
                "Package file of " + PythonCode.importName(f) + " - shows the public names and the files that define them.",
                "What does the package offer?", "High - the largest source package")));
        boolean onlyDoorsYet = true;
        for (PythonRanking.Step s : ranking.core()) {
            onlyDoorsYet &= s.usedBy() != null;
            String why = s.usedBy() != null ? "Front door - " + s.usedBy() + "; "
                    : s.extendedBy() == null ? "Core source file - " : "Base of " + s.extendedBy() + " - ";
            out.add(step(s.file(), why + ranking.defines(s.file()) + "; imported by "
                            + ranking.importers(s.file()) + " source file(s).",
                    onlyDoorsYet ? "What do users of the package meet first?" : s.extendedBy() == null
                            ? "Where is the main logic?" : "What does " + s.extendedBy() + " inherit?",
                    s.usedBy() != null ? "Medium - ranked by use in tests, examples and docs"
                            : "Medium - ranked by imports, complexity and use in the package API"));
        }
        ranking.commandFile().ifPresent(f -> out.add(step(f,
                "Command-line file - the code that 'python -m' starts; " + ranking.defines(f) + ".",
                "What happens when the package runs as a command?", "High - __main__.py starts it")));
        if (phase == ReadingPhase.BEFORE_BOUNDARY) {
            return out;
        }
        return ranking.testsFor(out.stream().map(ReadingRecommendation::displayName).toList()).stream().limit(4)
                .map(f -> step(f, "Test - shows the expected behavior of a file above.",
                        "How is this code expected to behave?", "Medium - its name matches that file")).toList();
    }

    @Override
    public Optional<ExpertQuestion> specialistQuestion(AtlasToolApi api, List<CentralComponentSummary> central) {
        return central.stream().filter(c -> c.language().equals("python")).findFirst().map(c ->
                new ExpertQuestion("Python specialist", "Code Atlas ranks " + c.displayName() + " first ("
                        + c.scoreBasis() + "). Which of its names may other projects use, and what must stay "
                        + "the same when it changes?", List.of(c.stableId()),
                        List.of(EvidenceRef.of(c.stableId())), ExpertQuestion.BASIS_CONFIRMED));
    }

    private static ReadingRecommendation step(String file, String reason, String question, String confidence) {
        return new ReadingRecommendation(0, "file:" + file, file, reason, question, List.of(),
                List.of(new EvidenceRef("file:" + file, file)), confidence);
    }

    private static List<String> firstEight(Set<String> files) {
        return files.stream().sorted().limit(8).toList();
    }

    @Override
    public List<String> limitations() {
        return List.of(
                "Project facts and console scripts come only from the pyproject.toml file in the root folder. "
                        + "setup.py and setup.cfg are not read. Optional dependencies and dependency groups are "
                        + "not listed.",
                "The role of a Python file (source, test, docs, example or tooling) comes from its path. A source "
                        + "folder with a name such as 'tests' or 'tools' gets the wrong role.",
                "A front door is a Python file that tests, examples or docs use through a public package or import "
                        + "directly. Calls are matched by name, so the number of files can be too high.",
                "Python files, classes and functions have no scanning cap; the cap below applies to other entities.");
    }

    private static List<String> names(AtlasToolApi api, EntityKind... kinds) {
        Predicate<Views.EntityView> inSource = e -> FileRole.of(OnboardingText.fileOf(e)) == FileRole.SOURCE;
        return List.of(kinds).stream().flatMap(k -> PythonCode.search(api, k).stream()).filter(inSource)
                .map(e -> PythonCode.importName(e.qualifiedName(), OnboardingText.fileOf(e))).toList();
    }

    private static SystemInventory.Category line(String label, List<String> names) {
        return new SystemInventory.Category(label, names.size(),
                names.stream().distinct().sorted().limit(5).toList());
    }
}
