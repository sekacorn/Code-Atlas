package com.codeatlas.parser.treesitter;

import com.codeatlas.analysis.AnalysisCoverage;
import com.codeatlas.core.CodeAtlasPipeline;
import com.codeatlas.core.PipelineConfig;
import com.codeatlas.core.PipelineResult;
import com.codeatlas.core.SavedScanCoverage;
import com.codeatlas.model.Entity;
import com.codeatlas.onboarding.OnboardingReport;
import com.codeatlas.onboarding.OnboardingService;
import com.codeatlas.onboarding.model.EntryPointSummary;
import com.codeatlas.onboarding.model.OnboardingOptions;
import com.codeatlas.onboarding.model.OnboardingResult;
import com.codeatlas.onboarding.model.ReadingRecommendation;
import com.codeatlas.onboarding.model.SystemInventory;
import com.codeatlas.tools.AtlasToolApi;
import com.codeatlas.tools.Views;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The contract between the Python parser and onboarding. The onboarding module tests use
 * stored facts, because the default build has no Python parser. This test scans a small
 * repository with the real parser, so a change in the parser that breaks onboarding fails here.
 */
class PythonOnboardingContractTest {

    @TempDir
    static Path work;

    private static OnboardingResult report;
    private static List<Views.ImportView> imports;
    private static List<Views.UnresolvedReference> unresolved;
    private static List<Views.NeighborView> shopDependencies;
    private static Views.EntityView total;
    private static List<String> modules;

    @BeforeAll
    static void scanAndOnboard() throws IOException {
        write("pyproject.toml", """
                [project]
                name = "shop"
                description = "Sells things."
                dependencies = ["click>=8"]

                [project.scripts]
                shop = "shop.cli:main"
                """);
        write("src/shop/__init__.py", "from .app import Shop as Shop\nfrom .cart import total as total\n");
        write("src/shop/__main__.py", "from .cli import main\n\nmain()\n");
        write("src/shop/app.py", """
                from .base import Service
                from .cart import total
                from .store import load


                class Shop(Service):
                    def checkout(self, items):
                        if not items:
                            return 0
                        return total(load(items))
                """);
        write("src/shop/base.py", """
                class Service:
                    def start(self):
                        return True
                """);
        write("src/shop/cart.py", """
                def total(items):
                    result = 0
                    for item in items:
                        if item:
                            result += item
                    return result


                def _hidden():
                    pass
                """);
        write("src/shop/store.py", "def load(items):\n    return items\n");
        write("src/shop/cli.py", """
                from .app import Shop


                def main():
                    Shop().checkout([1])


                if __name__ == "__main__":
                    main()
                """);
        write("tests/test_app.py", "from shop.app import Shop\n\n\ndef test_shop():\n    Shop()\n");
        write("examples/web/site.py", "from flask import Flask\n\napp = Flask(__name__)\n");

        Path index = Files.createDirectories(work.resolve("index")).resolve("atlas");
        PipelineResult scan = CodeAtlasPipeline.withDiscoveredParsers()
                .run(work.resolve("repo"), PipelineConfig.builder().indexPath(index).build());
        try (AtlasToolApi api = AtlasToolApi.open(index)) {
            report = new OnboardingService(api, OnboardingOptions.forRepository("shop", "test"), scan.coverage()).run();
            imports = api.getImports(null, Integer.MAX_VALUE).value();
            unresolved = api.getUnresolvedReferences(Integer.MAX_VALUE).value();
            shopDependencies = api.getDependencies("python:type:src.shop.app.Shop", Integer.MAX_VALUE).value();
            total = api.getEntity("python:function:src.shop.cart.total").value().orElseThrow();
            modules = api.searchEntities("", "NAMESPACE", "python", Integer.MAX_VALUE).value().stream()
                    .map(m -> m.qualifiedName() + " " + m.location().replaceFirst(":\\d+$", "")).toList();
        }
    }

    private static void write(String path, String content) throws IOException {
        Path file = work.resolve("repo").resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    // ---- the facts that onboarding reads ----

    @Test
    void everyPythonFileHasOneModuleNamedAfterItsPath() {
        assertEquals(List.of("examples.web.site examples/web/site.py", "src.shop src/shop/__init__.py",
                "src.shop.__main__ src/shop/__main__.py", "src.shop.app src/shop/app.py",
                "src.shop.base src/shop/base.py", "src.shop.cart src/shop/cart.py", "src.shop.cli src/shop/cli.py",
                "src.shop.store src/shop/store.py", "tests.test_app tests/test_app.py"), modules);
    }

    @Test
    void relativeAndAbsoluteImportsKeepTheirFullNameAndLine() {
        List<String> recorded = imports.stream().map(i -> i.importedName() + " " + i.location()).toList();
        assertTrue(recorded.contains("src.shop.base.Service src/shop/app.py:1"), recorded.toString());
        assertTrue(recorded.contains("shop.app.Shop tests/test_app.py:1"), recorded.toString());
        assertTrue(recorded.contains("flask.Flask examples/web/site.py:1"), recorded.toString());
    }

    @Test
    void callsOutsideFunctionsStartAtTheModule() {
        assertTrue(unresolved.stream().anyMatch(u -> u.kind().equals("CALLS") && u.targetName().equals("Flask")
                && u.fromId().equals("python:namespace:examples.web.site")
                && u.location().equals("examples/web/site.py:3")), unresolved.toString());
    }

    @Test
    void baseClassesAndMetricsAreRecorded() {
        assertTrue(shopDependencies.stream().anyMatch(n -> n.edge().kind().equals("INHERITS")
                && n.entity().stableId().equals("python:type:src.shop.base.Service")), shopDependencies.toString());
        assertEquals("src/shop/cart.py:1", total.location());
        assertEquals("3", total.attributes().get(Entity.Attributes.CYCLOMATIC_COMPLEXITY));
        assertEquals("6", total.attributes().get(Entity.Attributes.LINES_OF_CODE));
    }

    // ---- the report that results from them ----

    @Test
    void theReadingOrderFollowsTheRules() {
        List<String> order = report.readingOrder().stream().map(ReadingRecommendation::displayName).toList();
        assertEquals(List.of("pyproject.toml", "src/shop/__init__.py", "src/shop/app.py", "src/shop/base.py",
                "src/shop/cart.py", "src/shop/store.py", "src/shop/__main__.py", "src/shop/cli.py",
                "tests/test_app.py"), order);
    }

    @Test
    void entryPointsAreFoundAndExamplesAreMarked() {
        List<String> found = report.entryPoints().stream()
                .map((EntryPointSummary e) -> e.type() + ": " + e.displayName()).toList();
        assertEquals(List.of("Console script (pyproject.toml): shop -> shop.cli.main",
                "Python command (__main__.py): python -m shop", "Python package API: import shop",
                "Python web app in an example (inferred): examples/web/site.py"), found);
    }

    @Test
    void healthInventoryAndTextDescribePythonOnly() {
        assertEquals("PARTIAL", report.status());
        assertEquals(List.of("shop"), category("Python packages").examples());
        assertEquals(7, category("Python source files").count());
        assertEquals(2, category("Python classes in source files").count());
        assertEquals(6, category("Python functions & methods in source files").count());
        String text = OnboardingReport.toText(report);
        assertTrue(text.contains("src/shop/cart.py  - defines total  (score"), text);
        assertFalse(text.matches("(?s).*\\b(Java|Ada|JNI)\\b.*"), text);
        assertFalse(text.contains("was not analyzed"), text);
        assertTrue(text.contains("Description: \"Sells things.\""), text);
        assertTrue(text.contains("Dependencies: 1 declared: click (>=8)"), text);
    }

    @Test
    void aSavedScanGivesTheSameLinkRateAsTheScanThatMadeIt() throws IOException {
        // One reference with several targets, one with too many, one without a target and one recursive call.
        Path repo = work.resolve("links");
        Files.createDirectories(repo);
        StringBuilder code = new StringBuilder("def again():\n    again()\n\n\ndef use(x):\n    x.two()\n    x.many()\n    x.none()\n");
        for (int i = 0; i < 9; i++) {
            code.append("\n\nclass C").append(i).append(":\n    def many(self):\n        pass\n")
                    .append(i < 2 ? "\n    def two(self):\n        pass\n" : "");
        }
        Files.writeString(repo.resolve("links.py"), code.toString());
        Path index = Files.createDirectories(work.resolve("links-index")).resolve("atlas");
        PipelineResult scan = CodeAtlasPipeline.withDiscoveredParsers()
                .run(repo, PipelineConfig.builder().indexPath(index).build());
        assertEquals(2, scan.coverage().referencesResolved());
        assertEquals(1, scan.coverage().referencesUnresolved());
        assertEquals(1, scan.coverage().referencesAmbiguous());
        assertEquals(new AnalysisCoverage(1, 1, 0, 0, 0, SavedScanCoverage.REUSED_FILES_UNKNOWN, 0, 2, 1, 1),
                SavedScanCoverage.of(index));
    }

    private static SystemInventory.Category category(String name) {
        return report.inventory().categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow();
    }
}
