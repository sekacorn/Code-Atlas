package com.codeatlas.ui;

import com.codeatlas.core.CodeAtlasPipeline;
import com.codeatlas.core.PipelineConfig;
import com.codeatlas.index.AtlasStore;
import com.codeatlas.index.CacheEntry;
import com.codeatlas.index.CachedFileMeta;
import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.EvidenceKeys;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.model.SoftwareModel;
import com.codeatlas.model.SourceLocation;
import com.codeatlas.onboarding.ScanStatus;
import com.codeatlas.onboarding.StartHere;
import com.codeatlas.tools.AtlasToolApi;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The page of one file answers what is in it, what it uses and what uses it. */
class FilePageTest {

    /** Names that Windows does not permit as a file name can still be in a scan from another system. */
    static final String HOSTILE = "a b/\"><img src=x onerror=alert(1)>&'#?%2e+\u202e.py";
    private static final String HOSTILE_CLASS = "</title><script>alert(2)</script>";

    @TempDir
    static Path work;

    static AtlasToolApi scan(Path work, Map<String, String> sources) throws IOException {
        Path repo = Files.createTempDirectory(work, "repo");
        for (Map.Entry<String, String> source : sources.entrySet()) {
            Path file = repo.resolve(source.getKey());
            Files.createDirectories(file.getParent());
            Files.writeString(file, source.getValue());
        }
        Path index = Files.createTempDirectory(work, "index").resolve("atlas");
        CodeAtlasPipeline.withDiscoveredParsers().run(repo, PipelineConfig.builder().indexPath(index).build());
        return AtlasToolApi.open(index);
    }

    /** An index of Python files. An import is "from module-name", and a class is in each file. */
    static AtlasToolApi python(Path work, List<String> files, List<String[]> imports, String className,
                               String status)
            throws IOException {
        SoftwareModel model = new SoftwareModel();
        List<CacheEntry> results = new ArrayList<>();
        for (String f : files) {
            model.addEntity(Entity.builder(EntityKind.FILE, f).qualifiedName(f).language("python")
                    .location(SourceLocation.ofFile(f)).build());
            Entity type = Entity.builder(EntityKind.CLASS, className).qualifiedName(f + "." + className)
                    .language("python").location(SourceLocation.of(f, 3, 9))
                    .attribute(Entity.Attributes.CYCLOMATIC_COMPLEXITY, 4).build();
            model.addEntity(type);
            results.add(new CacheEntry(new CachedFileMeta(f, "hash", null, null, status, 1, 0, 0), List.of(), List.of()));
        }
        for (String[] i : imports) {
            model.addRelationship(Relationship.builder(RelationshipKind.IMPORTS, "file:" + i[0], i[1])
                    .resolved(false).location(SourceLocation.of(i[0], 7, 7))
                    .attribute(EvidenceKeys.TYPE_NAME, i[1]).build());
        }
        Path index = Files.createTempDirectory(work, "facts").resolve("atlas");
        try (AtlasStore store = AtlasStore.atPath(index)) {
            store.persistCompletedScan(store.beginScan("scan-facts", "facts", files.size()), model, Map.of(), results,
                    files.stream().collect(Collectors.toSet()), Map.of());
        }
        return AtlasToolApi.open(index);
    }

    private static final View VIEW = new View(Theme.AUTO, Spacing.STANDARD, "/file", "n");

    private static String main(String page) {
        return page.substring(page.indexOf("<main"), page.indexOf("</main>"));
    }

    private static String part(String page, String from, String to) {
        int start = page.indexOf(from);
        assertTrue(start >= 0, from + " is not in " + page);
        return page.substring(start, page.indexOf(to, start));
    }

    @Test
    void thePageAnswersTheThreeQuestionsInOrder() throws IOException {
        try (AtlasToolApi api = scan(work, new TreeMap<>(Map.of(
                "src/main/java/a/Shop.java", """
                        package a;
                        import b.Item;
                        import java.util.List;
                        public class Shop {
                            private int secret(int x) { return x > 0 ? 1 : 2; }
                            public Item find(List<Item> all) {
                                for (Item i : all) { if (i != null) { return i; } }
                                return null;
                            }
                        }
                        class Hidden { }
                        """,
                "src/main/java/b/Item.java", "package b;\npublic class Item { }\n",
                "src/test/java/a/ShopTest.java", "package a;\nclass ShopTest { Shop shop; }\n",
                "README.md", "# text\n")))) {
            String page = main(new Pages(api, "repo").file("src/main/java/a/Shop.java", null, VIEW));
            int last = 0;
            for (String heading : List.of("<h1>Shop.java</h1>", "What is in this file?", "What does it use?",
                    "What uses it?", "Complexity and line numbers", "Source code")) {
                assertTrue(page.indexOf(heading) > last || heading.startsWith("<h1>"), heading);
                last = page.indexOf(heading);
            }
            String contents = part(page, "What is in this file?", "What does it use?");
            assertTrue(contents.contains("It declares 2 classes and 2 methods."), contents);
            assertTrue(contents.indexOf(">Shop<") < contents.indexOf(">Hidden<"), "public names come first");
            assertTrue(contents.contains("class, 2 methods") && contents.contains("class, not public"), contents);

            String uses = part(page, "What does it use?", "What uses it?");
            assertTrue(uses.contains("<a href=\"/file?path=src%2Fmain%2Fjava%2Fb%2FItem.java\">"), uses);
            assertTrue(uses.contains("1 other imported name") && uses.contains("java.util.List"), uses);
            String usedBy = part(page, "What uses it?", "Complexity and line numbers");
            assertTrue(usedBy.contains("1 file uses it") && usedBy.contains("ShopTest.java</a> <span class=\"chip\">test"));
            assertTrue(usedBy.contains("Some real links can be missing."));

            String numbers = part(page, "Complexity and line numbers", "Source code");
            assertTrue(numbers.contains(">Shop.find(List&lt;Item&gt;)</a>") && numbers.contains(">Shop</a>"), numbers);
            assertTrue(numbers.contains("The highest complexity is 3") && numbers.contains("<td>6 to 9</td>"), numbers);
            assertTrue(page.contains("does not store source code"));
            assertTrue(page.contains("<code class=\"path\">src/main/java/a/Shop.java</code>"));

            String text = main(new Pages(api, "repo").file("README.md", null, VIEW));
            assertTrue(text.contains("has no parser for this type of file"), text);
            assertNull(new Pages(api, "repo").file("no/such/File.java", null, VIEW));
            assertNull(new Pages(api, "repo").file("../../etc/passwd", null, VIEW));
        }
    }

    @Test
    void anAdaBodyAndItsSpecificationShowTheirOwnLines() throws IOException {
        try (AtlasToolApi api = scan(work, Map.of(
                "nav.ads", "package Nav is\n\n   procedure Go (X : Integer);\nend Nav;\n",
                "nav.adb", "package body Nav is\n   procedure Go (X : Integer) is\n   begin\n      if X > 1 then\n"
                        + "         null;\n      end if;\n   end Go;\nend Nav;\n"))) {
            Pages pages = new Pages(api, "repo");
            String spec = main(pages.file("nav.ads", null, VIEW));
            String body = main(pages.file("nav.adb", null, VIEW));
            assertTrue(part(spec, "<table>", "</table>").contains("not measured"), spec);
            assertTrue(part(body, "<table>", "</table>").contains("<td>2</td><td>2"), body);
            assertTrue(body.contains("the package body uses its specification"));
            assertFalse(body.contains("not public"), "the body does not say what the specification makes public");
        }
    }

    @Test
    void theReadingPathLeadsFromFileToFile() throws IOException {
        List<String> files = List.of("a.py", "b.py", "c.py", "other.py");
        try (AtlasToolApi api = python(work, files, List.of(), "Thing", CachedFileMeta.ANALYZED)) {
            List<StartHere.Step> steps = List.of(step(1, "a.py"), step(2, ""), step(3, "b.py"), step(4, "a.py"), step(5, "c.py"));
            StartHere start = new StartHere(null, new ScanStatus(false, "", "", Map.of(), List.of()),
                    List.of(new StartHere.Group("Q", steps)), List.of(), List.of(), List.of());
            Pages pages = new Pages(api, "repo");
            assertEquals("Reading path, steps 1, 4 of 5|Next b.py", position(pages, "a.py", start));
            assertEquals("Reading path, step 3 of 5|Previous a.py|Next c.py", position(pages, "b.py", start));
            assertEquals("Reading path, step 5 of 5|Previous b.py", position(pages, "c.py", start));
            assertEquals("", position(pages, "other.py", start));
            assertEquals("", position(pages, "a.py", null));
        }
    }

    private static StartHere.Step step(int number, String file) {
        return new StartHere.Step(number, "", "name", file, "", false);
    }

    /** The line above the title as plain text. "Back to Start Here" is always first. */
    private static String position(Pages pages, String file, StartHere start) {
        String line = part(pages.file(file, start, VIEW), "<div class=\"position\">", "</div>");
        assertTrue(line.contains("<a href=\"/\">Back to Start Here</a>"));
        return line.substring(line.indexOf("</a>") + 4).replaceAll("</span><span>", "|").replaceAll("<[^>]+>", "")
                .replace(" file: ", " ");
    }

    @Test
    void aLongListFoldsAndKeepsEveryItem() throws IOException {
        List<String> users = IntStream.range(0, 12).mapToObj(i -> "u" + i + ".py").toList();
        List<String> files = new ArrayList<>(users);
        files.add("base.py");
        try (AtlasToolApi api = python(work, files, users.stream().map(u -> new String[] {u, "base.Thing"}).toList(),
                "Thing", CachedFileMeta.ANALYZED)) {
            String usedBy = part(new Pages(api, "repo").file("base.py", null, VIEW), "What uses it?", "Complexity and");
            assertTrue(usedBy.contains("12 files use it:") && usedBy.contains("<summary>Show all 12</summary>"), usedBy);
            assertEquals(12, usedBy.split("/file\\?path=", -1).length - 1);
            assertTrue(usedBy.contains("imports Thing (line 7)"));
        }
    }

    @Test
    void aFileThatWasNotReadSaysWhy() throws IOException {
        for (Map.Entry<String, String> e : Map.of(CachedFileMeta.FAILED, "could not read this file completely",
                CachedFileMeta.UNREADABLE, "is not text", CachedFileMeta.SKIPPED, "cannot read Python").entrySet()) {
            try (AtlasToolApi api = python(work, List.of("a.py"), List.of(), "Thing", e.getKey())) {
                assertTrue(new Pages(api, "repo").file("a.py", null, VIEW).contains(e.getValue()), e.getKey());
            }
        }
    }

    @Test
    void hostileNamesAreOnlyText() throws IOException {
        try (AtlasToolApi api = python(work, List.of(HOSTILE, "a.py"), List.of(
                new String[] {HOSTILE, "a.<b>x</b>"}, new String[] {HOSTILE, "<svg onload=alert(3)>"}),
                HOSTILE_CLASS, CachedFileMeta.ANALYZED)) {
            Pages pages = new Pages(api, "<repo>");
            StartHere start = new StartHere(null, new ScanStatus(false, "", "", Map.of(), List.of()),
                    List.of(new StartHere.Group("Q", List.of(step(1, HOSTILE), step(2, "a.py")))),
                    List.of(), List.of(), List.of());
            for (String page : List.of(pages.file(HOSTILE, start, VIEW), pages.file("a.py", start, VIEW))) {
                assertOnlyText(page);
            }
            assertTrue(pages.file("a.py", start, VIEW).contains("/file?path=" + Html.urlEncode(HOSTILE)));
        }
    }

    /** No name of the repository can open an element, and no text direction mark stays. */
    static void assertOnlyText(String page) {
        for (String element : List.of("<img", "<b>x", "<svg onload", "<script>", "\u202e")) {
            assertFalse(page.contains(element), element + " in " + page);
        }
        assertEquals(1, page.split("<script", -1).length - 1, "only the script of the explorer");
        assertEquals(1, page.split("</title>", -1).length - 1);
    }
}
