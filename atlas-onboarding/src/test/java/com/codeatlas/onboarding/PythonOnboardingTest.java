package com.codeatlas.onboarding;

import com.codeatlas.analysis.AnalysisCoverage;
import com.codeatlas.onboarding.model.EntryPointSummary;
import com.codeatlas.onboarding.model.OnboardingOptions;
import com.codeatlas.onboarding.model.OnboardingResult;
import com.codeatlas.onboarding.model.ReadingRecommendation;
import com.codeatlas.onboarding.model.ScanHealthSummary;
import com.codeatlas.onboarding.model.SystemInventory;
import com.codeatlas.tools.AtlasToolApi;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Onboarding of Python repositories, from stored facts: the default build has no Python parser. */
class PythonOnboardingTest {

    @TempDir
    Path work;

    private OnboardingResult onboard(List<String> facts, AnalysisCoverage coverage) throws IOException {
        try (AtlasToolApi api = PythonFacts.index(work.resolve("index"), facts)) {
            return run(api, work.resolve("index"), coverage);
        }
    }

    private static OnboardingResult run(AtlasToolApi api, Path index, AnalysisCoverage coverage) {
        return new OnboardingService(api, OnboardingOptions.forRepository("repo", "test"),
                coverage != null ? coverage : OnboardingTestSupport.savedCoverage(index.resolve("atlas"))).run();
    }

    /** A new scan of Flask: about half of its references are linked. */
    private static AnalysisCoverage flaskCoverage(int failedFiles) {
        return new AnalysisCoverage(236, 93 - failedFiles, 138, failedFiles, 5, 0, 13, 2298, 2291, 14);
    }

    private static int count(OnboardingResult r, String category) {
        return r.inventory().categories().stream().filter(c -> c.name().equals(category))
                .mapToInt(SystemInventory.Category::count).findFirst().orElse(-1);
    }

    private static void assertNoJavaOrAda(OnboardingResult r) {
        for (String report : List.of(OnboardingReport.toText(r), OnboardingReport.toJson(r),
                OnboardingReport.toHtml(r, "TIME"))) {
            report.lines().forEach(line -> assertFalse(line.matches(".*\\b(Java|Ada|JNI)\\b.*"), line));
        }
    }

    @Test
    void aLowLinkRateIsExplainedAndDoesNotMakeThePythonScanPoor() throws IOException {
        ScanHealthSummary health = onboard(PythonFacts.flask(), flaskCoverage(0)).scanHealth();
        assertEquals(ScanHealthSummary.PARTIAL, health.status());
        assertTrue(health.reasons().contains("50% of references resolved"));
        assertTrue(health.reasons().stream().anyMatch(r -> r.contains("many calls cannot be linked")));
    }

    @Test
    void aSavedScanUsesTheCountOfReferencesInEveryLanguage() throws IOException {
        for (String language : List.of("python", "java", "ada")) {
            List<String> facts = List.of("file\ta.x\t" + language, "module\ta\ta.x");
            try (AtlasToolApi api = PythonFacts.index(work.resolve(language), facts)) {
                ScanHealthSummary health = new OnboardingService(api, OnboardingOptions.forRepository("repo", "test"),
                        new AnalysisCoverage(1, 1, 0, 0, 0, -1, 0, 1, 2, 1)).run().scanHealth();
                assertEquals(25, health.resolutionRatePercent(), language);
            }
        }
    }

    @Test
    void failedFilesStillLowerTheStatus() throws IOException {
        AnalysisCoverage linked = new AnalysisCoverage(236, 235, 0, 1, 0, 0, 0, 100, 0, 0);
        assertEquals(ScanHealthSummary.PARTIAL, onboard(PythonFacts.flask(), linked).scanHealth().status());
        assertEquals(ScanHealthSummary.POOR, onboard(PythonFacts.flask(), flaskCoverage(60)).scanHealth().status());
    }

    @Test
    void aReusedScanCountsTheParsedPythonFiles() throws IOException {
        List<String> facts = new ArrayList<>(PythonFacts.flask());
        facts.remove("module\tsrc.flask.app\tsrc/flask/app.py");
        ScanHealthSummary health = onboard(facts, null).scanHealth();
        assertEquals(ScanHealthSummary.PARTIAL, health.status());
        assertEquals(82, health.filesAnalyzed());
        assertTrue(health.reasons().stream().anyMatch(r -> r.contains("1 of 83 Python file(s) were not analyzed")));
    }

    @Test
    void theDefaultBuildSaysThatPythonWasNotAnalyzed() throws IOException {
        // A real scan: this module has no Python parser, as in the default build.
        Path repo = Files.createDirectories(work.resolve("repo/shop"));
        Files.writeString(repo.resolve("__init__.py"), "from .db import connect\n");
        Files.writeString(repo.resolve("db.py"), "def connect():\n    pass\n");
        Files.writeString(work.resolve("repo/pyproject.toml"),
                "[project]\ndependencies = [\"click>=8\"]\n[project.scripts]\nshop = \"shop.db:connect\"\n");
        Files.writeString(repo.resolve("schema.sql"), "CREATE TABLE item (id INTEGER);\n");
        var scan = OnboardingTestSupport.scan(work.resolve("repo"), work.resolve("index").resolve("atlas"));
        try (AtlasToolApi api = scan.api()) {
            for (AnalysisCoverage coverage : new AnalysisCoverage[] {scan.coverage(), null}) {
                OnboardingResult r = run(api, work.resolve("index"), coverage);
                assertEquals("FAILED", r.status());
                String text = OnboardingReport.toText(r);
                assertTrue(text.contains("Python was not analyzed: none of the 2 Python file(s) was parsed."), text);
                assertTrue(text.contains("Use the download with 'with-python' in its name"), text);
                assertFalse(text.contains("defines no public"), "nothing is known about the content");
                // The project file needs no Python parser.
                assertTrue(text.contains("Dependencies: 1 declared: click (>=8)"), text);
                assertTrue(text.contains("shop -> shop.db:connect; Python was not analyzed, so the function was "
                        + "not checked [Console script (pyproject.toml)]"), text);
                assertFalse(OnboardingReport.toHtml(r, "TIME").contains("% of references resolved"));
                assertNoJavaOrAda(r);
            }
        }
    }

    @Test
    void aPythonReportHasNoJavaOrAdaTextAndKeepsTwelveStages() throws IOException {
        OnboardingResult r = onboard(PythonFacts.flask(), flaskCoverage(0));
        assertNoJavaOrAda(r);
        assertEquals(12, r.stages().size());
        assertEquals("NOT_APPLICABLE", r.stages().get(5).completeness().name());
        assertTrue(r.knownLimitations().stream().anyMatch(l -> l.contains("setup.py and setup.cfg are not read")));
    }

    @Test
    void aRepositoryWithoutADescribedLanguageHasNoJavaOrAdaText() throws IOException {
        assertNoJavaOrAda(onboard(List.of("file\tindex.js\tjavascript"), null));
    }

    @Test
    void inventoryKeepsSourceApartFromTestsDocsAndExamples() throws IOException {
        OnboardingResult r = onboard(PythonFacts.flask(), flaskCoverage(0));
        assertEquals(1, count(r, "Python packages"));
        assertEquals(24, count(r, "Python source files"));
        assertEquals(0, count(r, "Database tables"), "the only tables belong to an example");
        assertEquals(2, count(r, "Tables in tests, docs, examples and tooling"));
        assertEquals(List.of("flask contains 24 source file(s)"), r.orientation().majorModules());
        assertTrue(r.summary().answers().stream().anyMatch(a -> a.answer().equals("no modeled data store")));
    }

    private static List<String> entryPoints(OnboardingResult r) {
        return r.entryPoints().stream().map(e -> e.type() + ": " + e.displayName()).toList();
    }

    @Test
    void flaskEntryPointsHaveNoTestsAndMarkExamples() throws IOException {
        assertEquals(List.of(
                "Python command (__main__.py): python -m flask",
                "Python main function (inferred): flask.cli.main",
                "Python package API: import flask",
                "Python web app in an example (inferred): examples/celery/src/task_app/__init__.py",
                "Python web app in an example (inferred): examples/tutorial/flaskr/__init__.py",
                "Python web app in an example (inferred): examples/javascript/js_example/__init__.py"),
                entryPoints(onboard(PythonFacts.flask(), flaskCoverage(0))));
    }

    @Test
    void entryPointsNeedStructuralEvidence() throws IOException {
        List<String> facts = List.of(
                "file\tweb.py\tpython", "module\tweb\tweb.py",
                "import\tweb.py\tfastapi.FastAPI\tweb.py:1", "call\tpython:namespace:web\tFastAPI\tweb.py:3",
                // The same call name, but not from the framework.
                "file\tother.py\tpython", "module\tother\tother.py",
                "import\tother.py\tfastapi_tools.FastAPI\tother.py:1",
                "call\tpython:namespace:other\tFastAPI\tother.py:3",
                // A main function that only another function calls.
                "file\tjob.py\tpython", "module\tjob\tjob.py", "function\tjob.main\tjob.py:1\t2\t1\ttrue",
                "function\tjob.run\tjob.py:5\t2\t1\ttrue", "call\tpython:function:job.run\tmain\tjob.py:6",
                // A module that calls the main function of another module.
                "file\tstart.py\tpython", "module\tstart\tstart.py", "import\tstart.py\tjob.main\tstart.py:1",
                "call\tpython:namespace:start\tmain\tstart.py:2",
                // A package file that offers nothing from its own modules.
                "file\tpkg/__init__.py\tpython", "module\tpkg\tpkg/__init__.py",
                "import\tpkg/__init__.py\tos.path\tpkg/__init__.py:1");
        assertEquals(List.of("Python web app (inferred): web.py"), entryPoints(onboard(facts, null)));
    }

    @Test
    void exampleAppsAreAStartOnlyWhenNothingElseIs() throws IOException {
        assertEquals("python -m flask (Python command (__main__.py)); flask.cli.main (Python main function "
                        + "(inferred)); import flask (Python package API)",
                answer(onboard(PythonFacts.flask(), flaskCoverage(0)), "Where does it start?"));
        List<String> facts = with(file("examples/web.py", "flask.Flask"),
                "call\tpython:namespace:examples.web\tFlask\texamples/web.py:3");
        try (AtlasToolApi api = PythonFacts.index(work.resolve("example"), facts)) {
            assertEquals("examples/web.py (Python web app in an example (inferred))",
                    answer(run(api, work.resolve("example"), null), "Where does it start?"));
        }
    }

    @Test
    void namesAreShownAsImportedAndIdsStayAsStored() throws IOException {
        List<String> facts = with(file("src/shop/__init__.py"),
                "function\tsrc.shop.run\tsrc/shop/__init__.py:1\t30\t20\ttrue");
        OnboardingResult r = onboard(facts, null);
        assertTrue(r.risks().stream().anyMatch(k -> k.title().equals("High complexity: shop.run")
                && k.evidence().get(0).stableId().equals("src.shop.run")), r.risks().toString());
        assertEquals(List.of("shop.run"), r.inventory().categories().stream()
                .filter(c -> c.name().startsWith("Python functions")).findFirst().orElseThrow().examples());
        assertFalse(OnboardingReport.toText(r).contains("src.shop"));
        assertEquals("shop.app.App", PythonCode.importName("src.shop.app.App", "src/shop/app.py"));
        assertEquals("lib.App", PythonCode.importName("lib.App", "lib.py"));
    }

    @Test
    void theReportSaysHowTheTwoListsDiffer() throws IOException {
        OnboardingResult r = onboard(PythonFacts.flask(), flaskCoverage(0));
        assertTrue(OnboardingReport.toText(r).contains("Top components to read:\n  (This list ranks source files by score only. "));
        assertTrue(OnboardingReport.toHtml(r, "TIME").contains("<p>This list ranks source files by score only. "));
    }

    private static List<String> reading(OnboardingResult r) {
        return r.readingOrder().stream().map(ReadingRecommendation::displayName).toList();
    }

    /** The list was chosen by hand from the Flask source. The order of the last five may differ. */
    @Test
    void flaskReadingListMatchesTheAgreedFiles() throws IOException {
        List<String> agreed = List.of("pyproject.toml", "src/flask/__init__.py", "src/flask/app.py",
                "src/flask/sansio/app.py", "src/flask/sansio/scaffold.py", "src/flask/ctx.py",
                "src/flask/globals.py", "src/flask/wrappers.py", "src/flask/helpers.py", "src/flask/cli.py");
        List<String> first = reading(onboard(PythonFacts.flask(), flaskCoverage(0))).subList(0, 10);
        assertEquals(agreed.subList(0, 5), first.subList(0, 5));
        assertEquals(new TreeSet<>(agreed), new TreeSet<>(first));
    }

    /** Facts for a small file; every file gets the same code, so only imports change its rank. */
    private static List<String> file(String path, String... imports) {
        String module = PythonCode.moduleName(path);
        List<String> facts = new ArrayList<>(List.of("file\t" + path + "\tpython", "module\t" + module + "\t" + path));
        for (String i : imports) {
            facts.add("import\t" + path + "\t" + i + "\t" + path + ":1");
        }
        return facts;
    }

    @Test
    void onlyImportsByFullNameLiftAFile() throws IOException {
        List<String> facts = new ArrayList<>(file("shop/__init__.py"));
        facts.addAll(file("shop/used.py"));
        facts.addAll(file("shop/a.py", "shop.used.run", "elsewhere.db.connect"));
        facts.addAll(file("shop/db.py"));
        // Nothing imports db.py: the import in a.py has another full name.
        assertEquals(List.of("shop/__init__.py", "shop/used.py", "shop/a.py"), reading(onboard(facts, null)));
    }

    @Test
    void aBaseClassFileFollowsOnlyWhenTheFileImportsIt() throws IOException {
        List<String> facts = new ArrayList<>(file("shop/__init__.py"));
        facts.addAll(file("shop/app.py", "shop.base.Base", "shop.x", "shop.y"));
        facts.addAll(file("shop/base.py"));
        facts.addAll(file("shop/other.py"));
        facts.addAll(file("shop/x.py", "shop.y"));
        facts.addAll(file("shop/y.py", "shop.x"));
        facts.addAll(List.of("class\tshop.app.App\tshop/app.py:3\t5\t0\ttrue",
                "class\tshop.base.Base\tshop/base.py:1\t5\t0\ttrue",
                "class\tshop.other.Base\tshop/other.py:1\t5\t0\ttrue",
                "inherits\tpython:type:shop.app.App\tpython:type:shop.base.Base\tshop/app.py:3",
                "class\tshop.x.X\tshop/x.py:3\t5\t0\ttrue",
                // x.py has no trusted base class, so other.py must not follow it.
                "inherits\tpython:type:shop.x.X\tpython:type:shop.other.Base\tshop/x.py:3"));
        List<String> list = reading(onboard(facts, null));
        assertEquals(list.indexOf("shop/app.py") + 1, list.indexOf("shop/base.py"), list.toString());
        assertFalse(list.contains("shop/other.py"), "a link to a class that is not imported is not trusted");
    }

    @Test
    void theCommandLineFileIsWhatMainImports() throws IOException {
        List<String> facts = new ArrayList<>(file("shop/__init__.py"));
        facts.addAll(file("shop/__main__.py", "shop.cli.main"));
        facts.addAll(file("shop/cli.py"));
        facts.addAll(file("tests/test_cli.py"));
        facts.addAll(file("tests/test_other.py"));
        facts.add("file\tdocs/Makefile\tmake");
        List<String> list = reading(onboard(facts, null));
        assertEquals("shop/cli.py", list.get(list.size() - 2));
        assertEquals("tests/test_cli.py", list.get(list.size() - 1));
        assertFalse(list.contains("docs/Makefile"));
    }

    // ---- pyproject.toml ----

    private static final String FLASK_PROJECT = "project\tpyproject.toml\tprojectTable=true\tprojectName=Flask"
            + "\tprojectDescription=A simple framework.\tbuildBackend=flit_core.buildapi"
            + "\tdependencyCount=2\tdependencies=click>=8.1.3|tzdata; sys_platform == 'win32'"
            + "\tscripts=75~flask~flask.cli:main";

    private static List<String> with(List<String> facts, String... more) {
        List<String> all = new ArrayList<>(facts);
        all.addAll(List.of(more));
        return all;
    }

    private static String answer(OnboardingResult r, String question) {
        return r.summary().answers().stream().filter(a -> a.question().equals(question)).findFirst().orElseThrow()
                .answer();
    }

    private static List<String> project(OnboardingResult r) {
        return r.intake().project().facts().stream().map(f -> f.label() + ": " + f.value()).toList();
    }

    @Test
    void theProjectFileDescribesTheProject() throws IOException {
        OnboardingResult r = onboard(with(PythonFacts.flask(), FLASK_PROJECT), flaskCoverage(0));
        assertEquals(List.of("Name: Flask",
                "Description: \"A simple framework.\" (the project's own words, not checked by Code Atlas)",
                "Build backend: flit_core.buildapi",
                "Dependencies: 2 declared: click (>=8.1.3), tzdata (sys_platform == 'win32')",
                "Console scripts: flask = flask.cli:main"), project(r));
        assertTrue(answer(r, "What is this system?").startsWith("Flask (folder repo) - \"A simple framework.\" (the project's own "
                + "description, not checked by Code Atlas). Languages: "), answer(r, "What is this system?"));
        assertEquals("2291 unresolved reference(s); 2 declared dependency(ies) whose code was not scanned: "
                + "click, tzdata.", answer(r, "What remains unresolved?"));
        assertEquals(List.of("Python project (build backend: flit_core.buildapi)"), r.intake().buildSystems(),
                "docs/Makefile does not build the project");
        assertNoJavaOrAda(r);
    }

    @Test
    void aConsoleScriptIsLinkedToItsFunctionAndReplacesTheInferredMain() throws IOException {
        OnboardingResult r = onboard(with(PythonFacts.flask(), FLASK_PROJECT), flaskCoverage(0));
        assertEquals(List.of("Console script (pyproject.toml): flask -> flask.cli.main",
                "Python command (__main__.py): python -m flask", "Python package API: import flask"),
                entryPoints(r).subList(0, 3));
        EntryPointSummary script = r.entryPoints().get(0);
        assertEquals("python:function:src.flask.cli.main", script.stableId());
        assertEquals("DISCOVERED", script.resolutionStatus());
        assertEquals("pyproject.toml:75", script.evidence().get(0).location());
    }

    @Test
    void aConsoleScriptFollowsImportsAndNeverGuesses() throws IOException {
        List<String> facts = new ArrayList<>(file("src/shop/__init__.py", "src.shop.cli.main"));
        facts.addAll(file("src/shop/cli.py"));
        facts.addAll(file("src/shop/other.py", "src.shop.loop.run"));
        facts.addAll(file("src/shop/loop.py", "src.shop.other.run"));
        facts.add("function\tsrc.shop.cli.main\tsrc/shop/cli.py:4\t2\t1\ttrue");
        facts.add("project\tpyproject.toml\tprojectTable=true\tscripts=3~a~shop:main|4~b~shop.missing:main"
                + "|5~c~shop.cli:main [extra]|6~d~shop.other:run|7~e~shop");
        assertEquals(List.of("a -> shop.cli.main", "b -> shop.missing:main; that function was not found",
                "c -> shop.cli.main", "d -> shop.other:run; that function was not found",
                "e -> shop; that function was not found"),
                onboard(facts, null).entryPoints().stream().filter(e -> e.type().startsWith("Console"))
                        .map(EntryPointSummary::displayName).sorted().toList());
    }

    @Test
    void anUnreadFieldIsUnknownWithTheReasonAndNeverZero() throws IOException {
        List<String> code = file("shop/__init__.py");
        String file = "file\tpyproject.toml\ttoml";
        String all = "name, description, build backend, dependencies and console scripts, because ";
        assertUnknown(code, "Unknown: " + all + "there is no pyproject.toml in the root folder",
                "there is no pyproject.toml in the root folder");
        assertUnknown(with(code, file), null, "the saved scan did not read pyproject.toml; run 'atlas onboard' with --scan");
        assertUnknown(with(code, file, "project\tpyproject.toml\tinvalidFile=true"), null,
                "pyproject.toml is not valid TOML");
        assertUnknown(with(code, file, "project\tpyproject.toml"), null, "pyproject.toml has no [project] table");
        assertUnknown(with(code, file, "project\tpyproject.toml\tprojectTable=true"
                        + "\tdynamicFields=description,dependencies,scripts,name"), null,
                "pyproject.toml marks it as dynamic: the build sets it");
        assertUnknown(with(code, file, "project\tpyproject.toml\tprojectTable=true"
                        + "\tinvalidFields=dependencies,projectDescription"), null,
                "its value in pyproject.toml has the wrong type");
        assertUnknown(with(code, file, "project\tpyproject.toml\tprojectTable=true\tinvalidFields=dynamicFields"), null,
                "the list of dynamic fields in pyproject.toml has the wrong type");
    }

    private void assertUnknown(List<String> facts, String onlyFact, String reason) throws IOException {
        Path index = Files.createTempDirectory(work, "i");
        try (AtlasToolApi api = PythonFacts.index(index, facts)) {
            OnboardingResult r = run(api, index, null);
            if (onlyFact != null) {
                assertEquals(List.of(onlyFact), project(r));
            } else {
                assertTrue(project(r).contains("Dependencies: unknown, because " + reason), project(r).toString());
            }
            assertTrue(answer(r, "What is this system?").startsWith("repo - purpose unknown, because " + reason + ". "));
            assertTrue(answer(r, "What remains unresolved?").endsWith("; dependencies unknown, because " + reason + "."));
            String text = OnboardingReport.toText(r);
            assertFalse(text.contains("0 external"), text);
        }
    }

    @Test
    void aFieldThatAReadableProjectTableDoesNotHaveIsNotDeclared() throws IOException {
        OnboardingResult r = onboard(with(file("shop/__init__.py"), "file\tpyproject.toml\ttoml",
                "project\tpyproject.toml\tprojectTable=true"), null);
        assertEquals(List.of("Name: none declared", "Description: none declared", "Build backend: none declared",
                "Dependencies: none declared", "Console scripts: none declared"), project(r));
        assertTrue(answer(r, "What is this system?").startsWith("repo - purpose: none declared. Languages: "));
        assertTrue(answer(r, "What remains unresolved?").endsWith("; dependencies: none declared."));
        assertFalse(OnboardingReport.toText(r).contains("unknown, because"), OnboardingReport.toText(r));
    }

    @Test
    void onlyTheDynamicFieldsAreUnknown() throws IOException {
        OnboardingResult r = onboard(with(file("shop/__init__.py"), "file\tpyproject.toml\ttoml",
                "project\tpyproject.toml\tprojectTable=true\tdynamicFields=dependencies"), null);
        assertTrue(project(r).contains("Dependencies: unknown, because pyproject.toml marks it as dynamic: "
                + "the build sets it"), project(r).toString());
        assertTrue(project(r).contains("Console scripts: none declared"), project(r).toString());
    }

    @Test
    void theReportUsesTheNameOfTheProjectOrElseOfTheFolder() throws IOException {
        String table = "project\tpyproject.toml\tprojectTable=true";
        assertTitle("Shop & Co", "Shop & Co (folder repo)", with(file("shop/__init__.py"), "file\tpyproject.toml\ttoml",
                table + "\tprojectName=Shop & Co"));
        assertTitle("repo", "repo", with(file("shop/__init__.py"), "file\tpyproject.toml\ttoml",
                table + "\tprojectName=repo"));
        assertTitle("repo", "repo", with(file("shop/__init__.py"), "file\tpyproject.toml\ttoml", table));
        assertTitle("repo", "repo", file("shop/__init__.py"));
        assertTitle("repo", "repo", List.of("file\tApp.java\tjava", "file\tpyproject.toml\ttoml",
                table + "\tprojectName=helper"));
    }

    private void assertTitle(String title, String name, List<String> facts) throws IOException {
        Path index = Files.createTempDirectory(work, "i");
        try (AtlasToolApi api = PythonFacts.index(index, facts)) {
            OnboardingResult r = run(api, index, null);
            assertEquals("  CODE ATLAS ONBOARDING REPORT - " + title, OnboardingReport.toText(r).lines().toList().get(1));
            String html = OnboardingReport.toHtml(r, "TIME");
            String escaped = title.replace("&", "&amp;");
            assertTrue(html.contains("<title>Code Atlas Onboarding - " + escaped + "</title>"), html);
            assertTrue(html.contains("<p class=\"sub\">" + escaped + " "), html);
            assertEquals("  Name: " + name, OnboardingReport.toText(r).lines()
                    .filter(l -> l.startsWith("  Name: ")).findFirst().orElseThrow());
            assertTrue(html.contains("<th>Name</th><td>" + name.replace("&", "&amp;") + "</td>"), html);
            assertTrue(answer(r, "What is this system?").startsWith(name + " - "), answer(r, "What is this system?"));
            assertTrue(r.stages().get(0).output().startsWith(name + " - "), r.stages().get(0).output());
        }
    }

    @Test
    void anEmptyDependencyListIsNoneBecauseItWasRead() throws IOException {
        OnboardingResult r = onboard(with(file("shop/__init__.py"), "file\tpyproject.toml\ttoml",
                "project\tpyproject.toml\tprojectTable=true\tdependencyCount=0\tdependencies="), null);
        assertTrue(project(r).contains("Dependencies: none (the declared list is empty)"), project(r).toString());
    }

    @Test
    void setupFilesAreNamedAsNotRead() throws IOException {
        OnboardingResult r = onboard(with(file("shop/__init__.py"), "file\tsetup.py\tpython",
                "file\tsetup.cfg\tunknown", "file\ttools/setup.py\tpython"), null);
        assertTrue(project(r).get(1).startsWith("Not read: setup.py and setup.cfg (Code Atlas does not read this type"));
    }

    @Test
    void projectTextIsEscapedInHtml() throws IOException {
        OnboardingResult r = onboard(with(file("shop/__init__.py"), "file\tpyproject.toml\ttoml",
                "project\tpyproject.toml\tprojectTable=true\tprojectName=<b>x</b>"
                        + "\tprojectDescription=<script>alert(1)</script>\tbuildBackend=<i>"
                        + "\tdependencyCount=1\tdependencies=<img src=x>\tscripts=3~<u>~<a>:<b>"), null);
        String html = OnboardingReport.toHtml(r, "TIME");
        for (String tag : List.of("<script", "<b>x", "<i>&quot;", "<img", "<u>", "<a>", "backend: <i>")) {
            assertFalse(html.contains(tag), tag);
        }
        assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;"));
    }

    @Test
    void aProjectFileInAJavaRepositoryChangesNothing() throws IOException {
        List<String> facts = List.of("file\tA.java\tjava", "file\tpyproject.toml\ttoml");
        String expected;
        try (AtlasToolApi api = PythonFacts.index(work.resolve("without"), facts)) {
            expected = OnboardingReport.toJson(run(api, work.resolve("without"), null));
        }
        try (AtlasToolApi api = PythonFacts.index(work.resolve("with"), with(facts, FLASK_PROJECT))) {
            assertEquals(expected, OnboardingReport.toJson(run(api, work.resolve("with"), null)));
        }
    }

    @Test
    void pythonIsShownOnlyWhenItHasTheMostFiles() throws IOException {
        List<String> facts = List.of("file\ta.py\tpython", "module\ta\ta.py", "file\tA.java\tjava");
        try (AtlasToolApi api = PythonFacts.index(work.resolve("tie"), facts)) {
            assertEquals(-1, count(run(api, work.resolve("tie"), null), "Python source files"));
            assertEquals(List.of("1 Python file(s) were found and are not shown in the report, because "
                    + "Python is not the main language."), OnboardingService.languagesNotShown(api));
        }
        List<String> more = new ArrayList<>(facts);
        more.addAll(List.of("file\tb.py\tpython", "module\tb\tb.py"));
        try (AtlasToolApi api = PythonFacts.index(work.resolve("more"), more)) {
            OnboardingResult r = run(api, work.resolve("more"), null);
            assertEquals(2, count(r, "Python source files"));
            assertTrue(OnboardingReport.toText(r).contains("Java/Ada boundaries:"), "the Java section stays");
            assertEquals(List.of(), OnboardingService.languagesNotShown(api));
        }
    }

    @Test
    void aHiddenLanguageDoesNotChangeTheEntryPointsOfOtherLanguages() throws IOException {
        // The linker can match an Ada main unit to a Python function by its simple name.
        List<String> facts = List.of("file\ta.adb\tada", "file\tb.adb\tada", "file\ttool.py\tpython",
                "module\ttool\ttool.py", "function\ttool.main\ttool.py:1\t2\t1\ttrue",
                "declares-main\tP\tpython:function:tool.main\tp.gpr:3");
        assertEquals(List.of("other"), onboard(facts, null).entryPoints().stream()
                .map(EntryPointSummary::language).toList());
    }

    @Test
    void theDefaultBuildSaysNothingAboutHiddenPythonFiles() throws IOException {
        List<String> facts = List.of("file\ta.py\tpython", "file\tA.java\tjava", "file\tB.java\tjava");
        try (AtlasToolApi api = PythonFacts.index(work.resolve("index"), facts)) {
            assertEquals(List.of(), OnboardingService.languagesNotShown(api));
        }
    }

    @Test
    void thousandsOfPackagesAreNotSlow(@TempDir Path dir) throws IOException {
        List<String> facts = new ArrayList<>();
        for (int i = 0; i < 3000; i++) {
            facts.add("file\tp" + i + "/__init__.py\tpython");
            facts.add("module\tp" + i + "\tp" + i + "/__init__.py");
        }
        try (AtlasToolApi api = PythonFacts.index(dir, facts)) {
            OnboardingResult result = assertTimeoutPreemptively(Duration.ofSeconds(20),
                    () -> run(api, work, flaskCoverage(0)));
            String text = OnboardingReport.toText(result);
            assertTrue(text.contains("1. p0/__init__.py"), text);
        }
    }
}
