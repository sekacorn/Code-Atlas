package com.codeatlas.ui;

import com.codeatlas.index.CachedFileMeta;
import com.codeatlas.tools.AtlasToolApi;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The pages other than Start here, the file page and the map. */
class PagesTest {

    private static final View VIEW = new View(Theme.AUTO, Spacing.STANDARD, "/", "n");

    @TempDir
    Path work;

    @Test
    void deadCodeOfPythonIsExperimentalAndThatOfJavaIsNot() throws IOException {
        try (AtlasToolApi api = FilePageTest.python(work, List.of("a.py"), List.of(), "_unused",
                CachedFileMeta.ANALYZED)) {
            Pages pages = new Pages(api, "repo");
            String page = pages.deadCode(VIEW);
            assertTrue(page.contains("a.py._unused</a> <span class=\"chip\">experimental</span>"), page);
            assertTrue(page.contains("Results for Python are experimental."));
            assertTrue(pages.graph("dead-code", "<svg></svg>", VIEW).contains("Results for Python are experimental."));
            assertFalse(pages.graph("call", "<svg></svg>", VIEW).contains("Results for Python are experimental."));
            assertTrue(pages.overview(VIEW).contains("dead-code candidates, experimental for Python"));
        }
        try (AtlasToolApi api = FilePageTest.scan(work, Map.of(
                "a/Shop.java", "package a;\nclass Shop { private void unused() { } }\n"))) {
            Pages pages = new Pages(api, "repo");
            assertTrue(pages.deadCode(VIEW).contains("unused()"));
            assertFalse(pages.deadCode(VIEW).contains("experimental"));
            assertFalse(pages.overview(VIEW).contains("experimental"));
        }
    }

    /** A "pyproject.toml" has the language Python, but the map has only source files. */
    @Test
    void onlyAFileThatIsOnTheMapHasALinkToTheMap() throws IOException {
        try (AtlasToolApi api = FilePageTest.scan(work, Map.of(
                "pyproject.toml", "[project]\nname = \"shop\"\n", "a/Shop.java", "package a;\nclass Shop { }\n"))) {
            Pages pages = new Pages(api, "repo");
            assertFalse(pages.entity("project:pyproject.toml", VIEW).contains("/map?file="));
            assertTrue(pages.entity("java:type:a.Shop", VIEW).contains("/map?file=a%2FShop.java"));
        }
    }

    @Test
    void eachPlaceLinksToThePageOfTheFile() {
        assertEquals("<span class=\"loc\"><a href=\"/file?path=src%2Fa.py\">src/a.py:12</a></span>",
                Html.place("src/a.py:12"));
        assertEquals("<span class=\"loc\"><a href=\"/file?path=src%2Fa.py\">src/a.py</a></span>", Html.place("src/a.py"));
        assertEquals("<span class=\"loc\">unknown</span>", Html.place("unknown"));
    }

    @Test
    void aPageWithoutResultsSaysSo() throws IOException {
        try (AtlasToolApi api = FilePageTest.scan(work, Map.of("README.md", "# text\n"))) {
            Pages pages = new Pages(api, "repo");
            assertTrue(pages.deadCode(VIEW).contains("The scan has no candidate."));
            assertTrue(pages.complexity(VIEW).contains("The scan has no code above the limit."));
            assertTrue(pages.unresolved(VIEW).contains("The scan linked every reference."));
            assertTrue(pages.search("Shop", "", "", VIEW).contains("The scan has no such name."));
            assertTrue(pages.entity("file:README.md", VIEW).contains("other code can still use it."));
        }
    }

    @Test
    void hostileNamesAreOnlyTextOnEveryPage() throws IOException {
        String type = "_</title><script>alert(2)</script>";
        String file = FilePageTest.HOSTILE;
        try (AtlasToolApi api = FilePageTest.python(work, List.of(file, "a.py"), List.of(
                new String[] {file, "a.<b>x</b>"}, new String[] {file, "<svg onload=alert(3)>"}), type,
                CachedFileMeta.ANALYZED)) {
            Pages pages = new Pages(api, "<img src=x>");
            String id = api.searchEntities("alert(2)", "CLASS", null, 1).value().get(0).stableId();
            for (String page : List.of(pages.overview(VIEW), pages.search("alert", "", "", VIEW),
                    pages.search(type, type, type, VIEW), pages.entity("file:" + file, VIEW), pages.entity(id, VIEW),
                    pages.entity(type, VIEW), pages.lineage("file:" + file, type, VIEW), pages.lineage(type, "", VIEW),
                    pages.deadCode(VIEW), pages.complexity(VIEW), pages.unresolved(VIEW), pages.graph(type, "", VIEW),
                    pages.notFound("/" + type, VIEW))) {
                FilePageTest.assertOnlyText(page);
            }
            assertTrue(pages.deadCode(VIEW).contains("alert(2)"), "the test data reaches the pages");
            assertTrue(pages.unresolved(VIEW).contains("alert(3)"), "the test data reaches the pages");
        }
    }
}
