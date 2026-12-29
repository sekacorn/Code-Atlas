package com.codeatlas.onboarding;

import com.codeatlas.onboarding.model.OnboardingOptions;
import com.codeatlas.onboarding.model.ReadingRecommendation;
import com.codeatlas.tools.AtlasToolApi;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The files that people who use a package meet first come early in the reading order. */
class PythonFrontDoorsTest {

    @TempDir
    Path work;

    private List<ReadingRecommendation> steps(List<String> facts) throws IOException {
        try (AtlasToolApi api = PythonFacts.index(work, facts)) {
            return new OnboardingService(api, OnboardingOptions.forRepository("repo", "test"),
                    OnboardingTestSupport.savedCoverage(work.resolve("atlas"))).run().readingOrder();
        }
    }

    /** The files after the project file and the package file, without the first folders of the path. */
    private static List<String> sevenFiles(List<ReadingRecommendation> steps, String folder) {
        return steps.stream().map(ReadingRecommendation::displayName).skip(2).limit(7)
                .map(f -> f.replaceFirst("^" + folder, "")).toList();
    }

    private static String reason(List<ReadingRecommendation> steps, String file) {
        return steps.stream().filter(s -> s.displayName().equals(file)).findFirst().orElseThrow().reason();
    }

    // ---- real projects ----

    @Test
    void clickStartsWithItsDecorators() throws IOException {
        List<ReadingRecommendation> steps = steps(PythonFacts.project("click"));
        assertEquals(List.of("decorators.py", "core.py", "utils.py", "types.py", "exceptions.py", "termui.py",
                "shell_completion.py"), sevenFiles(steps, "src/click/"));
        assertEquals("Front door - used by 48 test and example files; defines version_option, command, "
                + "make_pass_decorator; imported by 2 source file(s).", reason(steps, "src/click/decorators.py"));
        assertTrue(reason(steps, "src/click/core.py").startsWith("Core source file - "));
    }

    @Test
    void requestsStartsWithItsApi() throws IOException {
        List<ReadingRecommendation> steps = steps(PythonFacts.project("requests"));
        assertEquals(List.of("api.py", "models.py", "utils.py", "sessions.py", "cookies.py", "adapters.py",
                "compat.py"), sevenFiles(steps, "src/requests/"));
        assertTrue(reason(steps, "src/requests/api.py").startsWith("Front door - used by 3 test files; "));
        assertTrue(reason(steps, "src/requests/sessions.py").startsWith("Front door - used by 1 test file; "));
    }

    /** All modules of HTTPX start with "_", but its package file passes on their names. */
    @Test
    void httpxStartsWithAPrivateFileThatThePackageOffers() throws IOException {
        assertEquals(List.of("_api.py", "_models.py", "_client.py", "_types.py", "_urls.py", "_config.py",
                "_exceptions.py"), sevenFiles(steps(PythonFacts.project("httpx")), "httpx/"));
    }

    /** The package file of Rich offers almost nothing: users import its modules directly. */
    @Test
    void richStartsWithTheModulesThatUsersImport() throws IOException {
        List<ReadingRecommendation> steps = steps(PythonFacts.project("rich"));
        assertEquals(List.of("console.py", "text.py", "jupyter.py", "style.py", "progress.py", "table.py",
                "segment.py"), sevenFiles(steps, "rich/"));
        assertTrue(reason(steps, "rich/progress.py").startsWith("Front door - used by 8 test and example files; "));
    }

    // ---- the single rules ----

    private static List<String> file(String path, String... imports) {
        List<String> facts = new ArrayList<>(List.of("file\t" + path + "\tpython",
                "module\t" + PythonCode.moduleName(path) + "\t" + path));
        for (String i : imports) {
            facts.add("import\t" + path + "\t" + i + "\t" + path + ":1");
        }
        return facts;
    }

    private static String function(String path, String name) {
        return "function\t" + PythonCode.moduleName(path) + "." + name + "\t" + path + ":1\t5\t1\ttrue";
    }

    private static String call(String path, String name) {
        return "call\tpython:namespace:" + PythonCode.moduleName(path) + "\t" + name + "\t" + path + ":2";
    }

    private static List<String> all(List<List<String>> files, String... more) {
        List<String> facts = new ArrayList<>();
        files.forEach(facts::addAll);
        facts.addAll(List.of(more));
        return facts;
    }

    private static List<String> doors(List<ReadingRecommendation> steps) {
        return steps.stream().filter(s -> s.reason().startsWith("Front door - "))
                .map(ReadingRecommendation::displayName).toList();
    }

    @Test
    void aPrivateFileIsAFrontDoorOnlyWhenThePackageOffersItsNames() throws IOException {
        List<ReadingRecommendation> steps = steps(all(List.of(file("shop/__init__.py", "shop._api.buy"),
                file("shop/_api.py", "shop._store.load"), file("shop/_store.py"),
                file("tests/test_shop.py", "shop.buy", "shop._store.load")),
                function("shop/_api.py", "buy"), function("shop/_store.py", "load")));
        assertEquals(List.of("shop/_api.py"), doors(steps));
    }

    @Test
    void aPrivateNameOfAPublicModuleIsNoUse() throws IOException {
        List<ReadingRecommendation> steps = steps(all(List.of(file("shop/__init__.py"), file("shop/cart.py"),
                file("shop/db.py", "shop.cart.total"), file("tests/test_cart.py", "shop.cart.total", "shop.db._open")),
                function("shop/cart.py", "total"), function("shop/db.py", "_open")));
        assertEquals(List.of("shop/cart.py"), doors(steps));
        assertTrue(reason(steps, "shop/cart.py").startsWith("Front door - used by 1 test file; "));
    }

    @Test
    void aNameThatThePackageOffersComesBeforeAModuleThatTestsImport() throws IOException {
        List<ReadingRecommendation> steps = steps(all(List.of(file("shop/__init__.py", "shop.api.buy"),
                file("shop/api.py", "shop.compat.fix"), file("shop/compat.py"),
                file("tests/test_a.py", "shop.compat.fix"), file("tests/test_b.py", "shop.compat.fix"),
                file("docs/conf.py", "shop"), file("examples/one.py", "shop")),
                function("shop/api.py", "buy"), function("shop/compat.py", "fix"),
                call("docs/conf.py", "buy"), call("examples/one.py", "buy")));
        assertEquals(List.of("shop/api.py", "shop/compat.py"), steps.stream().skip(1).limit(2)
                .map(ReadingRecommendation::displayName).toList());
        assertTrue(reason(steps, "shop/api.py").startsWith("Front door - used by 2 example and docs files; "));
    }

    @Test
    void aFileOfExceptionsIsNoFrontDoor() throws IOException {
        List<ReadingRecommendation> steps = steps(all(List.of(file("shop/__init__.py", "shop.errors.Failed", "shop.api.buy"),
                file("shop/errors.py"), file("shop/api.py", "shop.errors.Failed"),
                file("tests/test_a.py", "shop.Failed"), file("tests/test_b.py", "shop.Failed", "shop.buy")),
                "class\tshop.errors.Base\tshop/errors.py:1\t5\t0\ttrue",
                "class\tshop.errors.Failed\tshop/errors.py:9\t5\t0\ttrue",
                "extends\tpython:type:shop.errors.Base\tValueError\tshop/errors.py:1",
                "extends\tpython:type:shop.errors.Failed\tBase\tshop/errors.py:9",
                function("shop/api.py", "buy")));
        assertEquals(List.of("shop/api.py"), doors(steps));
    }

    /** The parser records {@code from .fields import *} as an import of the module. */
    @Test
    void aNameThatPassesThroughAStarImportIsFound() throws IOException {
        List<ReadingRecommendation> steps = steps(all(List.of(file("shop/__init__.py", "shop.fields"),
                file("shop/fields.py"), file("shop/other.py", "shop.fields.Text"),
                file("tests/test_fields.py", "shop.Text")),
                "class\tshop.fields.Text\tshop/fields.py:1\t5\t0\ttrue"));
        assertEquals(List.of("shop/fields.py"), doors(steps));
    }

    /** Users of a large framework import its sub-packages, so each sub-package gives its most used file. */
    @Test
    void aFrameworkShowsOneFileForEachSubPackageThatUsersMeet() throws IOException {
        List<List<String>> files = new ArrayList<>(List.of(file("web/__init__.py"),
                file("web/forms/__init__.py", "web.forms.fields.Field"), file("web/forms/fields.py", "web.utils.text.wrap"),
                file("web/forms/widgets/__init__.py", "web.forms.widgets.base.Input"),
                file("web/forms/widgets/base.py", "web.utils.text.wrap"),
                file("web/urls/__init__.py", "web.urls.conf.path"), file("web/urls/conf.py", "web.utils.text.wrap"),
                file("web/utils/__init__.py"), file("web/utils/text.py")));
        for (int i = 0; i < 6; i++) {
            files.add(file("tests/test_text" + i + ".py", "web.utils.text.wrap"));
        }
        for (int i = 0; i < 4; i++) {
            files.add(file("tests/test_form" + i + ".py", "web.forms.Field", "web.forms.widgets.Input"));
        }
        for (int i = 0; i < 3; i++) {
            files.add(file("tests/test_url" + i + ".py", "web.urls.path"));
        }
        List<ReadingRecommendation> steps = steps(all(files,
                "class\tweb.forms.fields.Field\tweb/forms/fields.py:1\t5\t0\ttrue",
                "class\tweb.forms.widgets.base.Input\tweb/forms/widgets/base.py:1\t5\t0\ttrue",
                function("web/urls/conf.py", "path"), function("web/utils/text.py", "wrap")));
        // Packages that offer names come first. The widgets are inside the forms, so they are not a subject of their own.
        assertEquals(List.of("web/forms/fields.py", "web/urls/conf.py", "web/utils/text.py"), doors(steps));
        assertEquals(List.of("What do users of the package meet first?"), steps.stream()
                .filter(s -> s.reason().startsWith("Front door - "))
                .map(ReadingRecommendation::questionAnswered).distinct().toList());
    }

    @Test
    void withoutTestsExamplesAndDocsTheCoreFilesKeepTheirOrder() throws IOException {
        List<ReadingRecommendation> steps = steps(all(List.of(file("shop/__init__.py", "shop.api.buy"),
                file("shop/api.py", "shop.store.load"), file("shop/store.py"), file("shop/cli.py", "shop.store.load")),
                function("shop/api.py", "buy"), function("shop/store.py", "load")));
        assertFalse(steps.isEmpty());
        assertEquals(List.of(), doors(steps));
    }
}
