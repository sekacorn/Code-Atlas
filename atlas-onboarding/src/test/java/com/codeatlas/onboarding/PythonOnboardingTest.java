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
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Onboarding of Python repositories, from stored facts: the default build has no Python parser. */
class PythonOnboardingTest {

    @TempDir
    Path work;

    private OnboardingResult onboard(List<String> facts, AnalysisCoverage coverage) throws IOException {
        try (AtlasToolApi api = PythonFacts.index(work.resolve("index"), facts)) {
            return run(api, coverage);
        }
    }

    private static OnboardingResult run(AtlasToolApi api, AnalysisCoverage coverage) {
        return new OnboardingService(api, OnboardingOptions.forRepository("repo", "test"), coverage).run();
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
        Files.writeString(repo.resolve("schema.sql"), "CREATE TABLE item (id INTEGER);\n");
        var scan = OnboardingTestSupport.scan(work.resolve("repo"), work.resolve("index").resolve("atlas"));
        try (AtlasToolApi api = scan.api()) {
            for (AnalysisCoverage coverage : new AnalysisCoverage[] {scan.coverage(), null}) {
                OnboardingResult r = run(api, coverage);
                assertEquals("FAILED", r.status());
                String text = OnboardingReport.toText(r);
                assertTrue(text.contains("Python was not analyzed: none of the 2 Python file(s) was parsed."), text);
                assertTrue(text.contains("Build it with -Ptreesitter"), text);
                assertFalse(text.contains("defines no public"), "nothing is known about the content");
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
        assertTrue(r.knownLimitations().stream().anyMatch(l -> l.startsWith("Console scripts were not read")));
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
    void onlyImportsFromSourceFilesByFullNameLiftAFile() throws IOException {
        List<String> facts = new ArrayList<>(file("shop/__init__.py"));
        facts.addAll(file("shop/used.py"));
        facts.addAll(file("shop/a.py", "shop.used.run", "elsewhere.db.connect"));
        facts.addAll(file("shop/db.py"));
        facts.addAll(file("tests/test_db.py", "shop.db.connect"));
        facts.addAll(file("examples/demo.py", "shop.db.connect"));
        // Nothing in the source imports db.py: one import has another full name, two come from other roles.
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

    @Test
    void pythonIsShownOnlyWhenItHasTheMostFiles() throws IOException {
        List<String> facts = List.of("file\ta.py\tpython", "module\ta\ta.py", "file\tA.java\tjava");
        try (AtlasToolApi api = PythonFacts.index(work.resolve("tie"), facts)) {
            assertEquals(-1, count(run(api, null), "Python source files"));
            assertEquals(List.of("1 Python file(s) were found and are not shown in the report, because "
                    + "Python is not the main language."), OnboardingService.languagesNotShown(api));
        }
        List<String> more = new ArrayList<>(facts);
        more.addAll(List.of("file\tb.py\tpython", "module\tb\tb.py"));
        try (AtlasToolApi api = PythonFacts.index(work.resolve("more"), more)) {
            OnboardingResult r = run(api, null);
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
}
