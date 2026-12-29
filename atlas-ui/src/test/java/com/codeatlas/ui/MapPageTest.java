package com.codeatlas.ui;

import com.codeatlas.index.CachedFileMeta;
import com.codeatlas.tools.AtlasToolApi;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The map has limits, each box is a link, and the list below has the same links. */
class MapPageTest {

    @TempDir
    Path work;

    private static final View VIEW = new View(Theme.AUTO, Spacing.STANDARD, "/map", "n");
    private static final String PROOF =
            "The map shows only links that Code Atlas can prove, so some real links can be missing.";

    private AtlasToolApi python(List<String> files, String... imports) throws IOException {
        return FilePageTest.python(work, files, Stream.of(imports).map(i -> i.split(" ")).toList(), "Thing",
                CachedFileMeta.ANALYZED);
    }

    private static int count(String text, String regex) {
        return (int) Pattern.compile(regex).matcher(text).results().count();
    }

    private static String drawing(String page) {
        return page.substring(page.indexOf("<div class=\"map\""), page.indexOf("</svg></div>"));
    }

    private static String list(String page) {
        return page.substring(page.indexOf("<h2 id=\"list\">"), page.indexOf("</main>"));
    }

    @Test
    void theMapOpensOnTheMainSourceCode() throws IOException {
        List<String> files = new ArrayList<>(List.of("src/shop/__init__.py", "src/shop/app.py", "src/shop/db/__init__.py",
                "src/shop/db/store.py", "src/shop/cart.py"));
        for (int i = 0; i < 20; i++) {
            files.add("tests/test_" + i + ".py");
            files.add("examples/e" + i + ".py");
        }
        try (AtlasToolApi api = python(files, "src/shop/app.py src.shop.db.store.load", "src/shop/app.py src.shop.cart",
                "tests/test_1.py shop.app.App")) {
            Pages pages = new Pages(api, "repo");
            String page = pages.map(null, null, VIEW);
            assertTrue(page.contains("<h1>Map of src/shop/</h1>"));
            assertTrue(page.contains(PROOF));
            assertEquals(2, count(drawing(page), "class=\"arrow"), "one arrow to the folder db and one to cart.py");
            assertTrue(list(page).contains("uses <a href=\"/map?file=src%2Fshop%2Fcart.py\">cart.py</a>, "
                    + "<a href=\"/map?folder=src%2Fshop%2Fdb%2F\">db/</a>"), list(page));
            String root = pages.map("", null, VIEW);
            assertTrue(root.contains(">src/shop/</text>"), "a folder with only one folder is not a step of its own");
            assertTrue(root.contains("20 files, test") && root.contains("20 files, example"));
            assertEquals(pages.map("src/shop", null, VIEW), page, "the / at the end is optional");
        }
    }

    @Test
    void aMixedRepositoryOpensWithAllItsLanguages() throws IOException {
        try (AtlasToolApi api = FilePageTest.scan(work, Map.of(
                "ada/nav.ads", "package Nav is\nend Nav;\n", "ada/main.adb", "with Nav;\nprocedure Main is\nbegin\n   null;\nend Main;\n",
                "java/com/example/Alpha.java", "package com.example;\nclass Alpha { Beta b; }\n",
                "java/com/example/Beta.java", "package com.example;\nclass Beta { }\n",
                "java/com/example/Gamma.java", "package com.example;\nclass Gamma { }\n"))) {
            Pages pages = new Pages(api, "repo");
            String page = pages.map(null, null, VIEW);
            assertTrue(page.contains(">ada/</text>") && page.contains(">java/com/example/</text>"), page);
            assertEquals(1, count(drawing(pages.map("ada/", null, VIEW)), "class=\"arrow"));
            assertEquals(1, count(drawing(pages.map("java/com/example/", null, VIEW)), "class=\"arrow"));
        }
    }

    @Test
    void aLargeFolderShowsThirtyBoxesAndListsTheRest() throws IOException {
        List<String> files = new ArrayList<>();
        List<String> imports = new ArrayList<>();
        for (int i = 100; i < 135; i++) {
            files.add("pkg/m" + i + ".py");
            if (i >= 110) {
                imports.add("pkg/m" + i + ".py pkg.m134");
                imports.add("pkg/m" + i + ".py pkg.m133");
            }
        }
        imports.add("pkg/m100.py pkg.m101");
        files.add("pkg/__init__.py");
        try (AtlasToolApi api = python(files, imports.toArray(String[]::new))) {
            String page = new Pages(api, "repo").map("pkg/", null, VIEW);
            assertTrue(page.contains("Shown: 30 of 36, the ones with the most links. <a href=\"#list\">See the full list</a>"));
            assertEquals(30, count(drawing(page), "<a id=\"b\\d+\" href=\"/map\\?file="));
            assertEquals(30, count(drawing(page), "<rect "), "each box is a link");
            assertTrue(page.contains("Not on the map: 6"));
            String shown = list(page).substring(0, list(page).indexOf("Not on the map"));
            assertEquals(count(drawing(page), "class=\"arrow"), count(shown, "<a href") - 30, "the list has the same links");
            assertTrue(list(page).contains(">m134.py</a>"));
        }
    }

    @Test
    void theMapOfAFileHasAtMostEightFilesOnEachSide() throws IOException {
        List<String> files = new ArrayList<>(List.of("middle.py"));
        List<String> imports = new ArrayList<>();
        for (int i = 10; i < 22; i++) {
            files.add("user" + i + ".py");
            files.add("used" + i + ".py");
            imports.add("user" + i + ".py middle.Thing");
            imports.add("middle.py used" + i + ".Thing");
        }
        files.add("tests/test_a.py");
        imports.add("tests/test_a.py middle.Thing");
        try (AtlasToolApi api = python(files, imports.toArray(String[]::new))) {
            String page = new Pages(api, "repo").map(null, "middle.py", VIEW);
            assertEquals(17, count(drawing(page), "<a id="));
            assertEquals(16, count(drawing(page), "class=\"arrow"));
            assertTrue(page.contains("Shown: 8 of 13 files that use this file.")
                    && page.contains("Shown: 8 of 12 files that this file uses."));
            assertTrue(page.contains("href=\"/file?path=middle.py#used-by\"") && page.contains("/file?path=middle.py#uses"));
            assertTrue(drawing(page).contains("class=\"selected\""));
            for (String title : List.of("Uses this file", "Selected", "This file uses")) {
                assertTrue(drawing(page).contains(">" + title + "</text>"), title);
            }
            assertEquals(16, count(list(page), "<li><a href=\"/file\\?path="));
            assertFalse(page.contains("test_a.py"), "source files come before tests");
            assertTrue(page.contains(PROOF));
        }
    }

    @Test
    void filesOnBothSidesAndFilesWithoutLinksWork() throws IOException {
        try (AtlasToolApi api = python(List.of("a.py", "b.py", "alone.py"), "a.py b.Thing", "b.py a.Thing")) {
            Pages pages = new Pages(api, "repo");
            assertEquals(3, count(drawing(pages.map(null, "a.py", VIEW)), "<a id="));
            String alone = pages.map(null, "alone.py", VIEW);
            assertEquals(1, count(drawing(alone), "<a id="));
            assertTrue(alone.contains("Code Atlas can prove no link here."));
            String root = pages.map("", null, VIEW);
            assertEquals(2, count(drawing(root), "class=\"arrow"), "one arrow for each direction");
            assertTrue(drawing(root).contains(">No proven link here</text>"));
            assertNull(pages.map("missing/", null, VIEW));
            assertNull(pages.map(null, "missing.py", VIEW));
        }
    }

    @Test
    void aScanWithoutPythonJavaOrAdaSaysSo() throws IOException {
        try (AtlasToolApi api = FilePageTest.scan(work, Map.of("README.md", "# text\n"))) {
            assertTrue(new Pages(api, "repo").map(null, null, VIEW).contains("This scan has none of these files."));
        }
    }

    @Test
    void theMapSaysWhenFilesWereNotRead() throws IOException {
        try (AtlasToolApi api = FilePageTest.python(work, List.of("a.py", "b.py"), List.of(), "Thing", CachedFileMeta.SKIPPED)) {
            assertTrue(new Pages(api, "repo").map(null, null, VIEW)
                    .contains("Code Atlas did not read 2 of 2 files here, so their links are missing."));
        }
    }

    @Test
    void hostileNamesAreOnlyText() throws IOException {
        String folder = FilePageTest.HOSTILE.replace(".py", "");
        try (AtlasToolApi api = python(List.of(FilePageTest.HOSTILE, "a.py", folder + "/x.py", folder + "/y.py"),
                FilePageTest.HOSTILE.replace(" ", "\u00a0") + " a.Thing")) {
            Pages pages = new Pages(api, "<repo>");
            for (String page : List.of(pages.map("", null, VIEW), pages.map(folder, null, VIEW),
                    pages.map("a b/", null, VIEW), pages.map(null, FilePageTest.HOSTILE, VIEW),
                    pages.map(null, folder + "/x.py", VIEW))) {
                FilePageTest.assertOnlyText(page.replaceAll("<title>[^<]*</title><rect", "<rect"));
            }
        }
    }

    @Test
    void aLongNameKeepsItsStartAndItsEnd() {
        assertEquals("short.py", MapDrawing.shorten("short.py", 24));
        assertEquals("gnatcol…stem__win32.ads", MapDrawing.shorten("gnatcoll-mmap-system__win32.ads", 23));
        assertEquals("😀😀…😀😀😀😀", MapDrawing.shorten("😀".repeat(9), 7));
    }
}
