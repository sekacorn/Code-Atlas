package com.codeatlas.ui;

import com.codeatlas.tools.AtlasToolApi;
import com.codeatlas.tools.FileRole;
import com.codeatlas.tools.Views;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** "What can break if I change this?", asked about real code: Option in Click and Owner in spring-petclinic. */
class UsabilityTest {

    private static final View VIEW = new View(Theme.AUTO, Spacing.STANDARD, "/", "n");
    private static final String OPTION = "python:type:src.click.core.Option";
    private static final String OWNER = "java:type:org.springframework.samples.petclinic.owner.Owner";

    @TempDir
    Path work;

    // ---- search ----

    @Test
    void optionInClickShowsTheClassFirst() throws Exception {
        try (AtlasToolApi api = Facts.index(work, "click-option")) {
            List<Views.EntityView> found = assertOrder(api, "option");
            assertEquals(OPTION, found.get(0).stableId());
            assertEquals("python:function:src.click.decorators.option", found.get(1).stableId());

            String page = text(new Pages(api, "click").search("option", "", "", VIEW));
            assertTrue(page.contains("class | Option click.core.Option | src/click/core.py | 3493 |"), page);
            assertTrue(page.contains("function | option click.decorators.option | src/click/decorators.py | 348 |"), page);
            assertTrue(page.contains("Shown: the best 100 of 262 results."), "the page says that there are more: " + page);
            assertTrue(page.contains("choose a kind"), "and how to get fewer: " + page);
            assertFalse(page.contains("src.click"), page);
        }
    }

    @Test
    void ownerInPetclinicShowsTheClassFirst() throws Exception {
        try (AtlasToolApi api = Facts.index(work, "petclinic-owner")) {
            assertEquals(OWNER, assertOrder(api, "owner").get(0).stableId());
            assertEquals(OWNER, assertOrder(api, "OWNER").get(0).stableId(), "upper case changes nothing");
            String page = new Pages(api, "petclinic").search("owner", "", "", VIEW);
            assertTrue(text(page).contains("src/main/java/org/springframework/samples/petclinic/owner/Owner.java | 48 |"),
                    text(page));
        }
    }

    @Test
    void theFiltersListTheKindsAndLanguagesOfTheProject() throws Exception {
        try (AtlasToolApi api = Facts.index(work, "click-option")) {
            Pages pages = new Pages(api, "click");
            String page = pages.search("option", "CLASS", "", VIEW);
            assertTrue(page.contains("<select name=\"kind\""), page);
            assertTrue(page.contains("<select name=\"language\""), page);
            assertTrue(page.contains("<option value=\"CLASS\" selected>class (" + api.countEntities(true).get("CLASS")
                    + ")</option>"), page);
            assertFalse(page.contains("<option value=\"RECORD\""), "the project has no records");
            assertFalse(text(page).contains("function |"), "only classes are in the results");
            assertTrue(text(pages.search("option", "", "", VIEW)).contains(".py test |"), "tests have a label");
        }
    }

    /** The groups are in order over the whole result, not only in the part that the page shows. */
    private static List<Views.EntityView> assertOrder(AtlasToolApi api, String text) {
        List<Views.EntityView> all = api.searchByRelevance(text, null, null, 100_000).value();
        assertTrue(all.size() > 100, "the search needs a limit");
        assertEquals(all.subList(0, 100), api.searchByRelevance(text, null, null, 100).value());
        String needle = text.toLowerCase(Locale.ROOT);
        List<Integer> groups = new ArrayList<>();
        for (Views.EntityView e : all) {
            String name = e.name().toLowerCase(Locale.ROOT);
            String file = Html.fileOf(e.location());
            int match = name.equals(needle) ? 0 : name.startsWith(needle) ? 1 : name.contains(needle) ? 2 : 3;
            int role = FileRole.isTest(file) ? 1 : FileRole.isExample(file) ? 2 : FileRole.isDocs(file) ? 3 : 0;
            groups.add(match * 10 + role);
        }
        assertEquals(groups.stream().sorted().toList(), groups);
        assertTrue(groups.containsAll(List.of(0, 10, 20, 30)), "the data has each group: " + groups);
        return all;
    }

    // ---- the page of a class ----

    @Test
    void theOptionPageAnswersWhatCanBreak() throws Exception {
        try (AtlasToolApi api = Facts.index(work, "click-option")) {
            String html = new Pages(api, "click").entity(OPTION, VIEW);
            String page = text(html);
            assertInOrder(page, "Class in src/click/core.py, line 3493", "click.core.Option, also click.Option",
                    "What can break if you change it", "19 files use it", "Source (4 files)",
                    "makes it available as click.Option (line 15)", "src/click/core.py (its own file)",
                    "_OptTables names it in a type hint (lines 977, 980, 983)",
                    "Command._build_opt_tables checks for it with isinstance() or issubclass() (line 1470)",
                    "Tests (15 files)", "has a subclass of it as click.Option (line 1233)",
                    "The list can miss", "It includes uses through the package, as click.Option.",
                    "What it uses", "Extends Parameter", "Its members", "get_help_record", "7 private members",
                    "_parse_decls", "Technical details", "Name in the index");
            assertFalse(page.contains("Examples ("), "no example uses Option, and no empty group says so");
            assertPlain(page);
            assertTrue(html.contains("href=\"/file?path=src%2Fclick%2Fcore.py\""), "a link to the page of the file");
            assertTrue(html.contains("Show its file on the map"));
            assertTrue(html.contains("<details class=\"more\"><summary>Technical details</summary>"), "folded without a script");
        }
    }

    @Test
    void theOwnerPageAnswersWhatCanBreak() throws Exception {
        try (AtlasToolApi api = Facts.index(work, "petclinic-owner")) {
            String page = text(new Pages(api, "petclinic").entity(OWNER, VIEW));
            assertInOrder(page, "Class in src/main/java/org/springframework/samples/petclinic/owner/Owner.java, line 48",
                    "What can break if you change it", "9 files use it", "Source (3 files)", "OwnerController",
                    "Tests (6 files)", "The list can miss", "Possible uses in 1 file", "OwnerRepository loads and saves it",
                    "What it uses", "Extends Person", "Its members", "getPet(String)", "Technical details");
            assertPlain(page);
        }
    }

    private static void assertInOrder(String page, String... parts) {
        int at = 0;
        for (String part : parts) {
            int next = page.indexOf(part, at);
            assertTrue(next >= 0, "missing after " + at + ": " + part + "\n" + page);
            at = next;
        }
    }

    private static void assertPlain(String page) {
        for (String word : List.of("CONTAINS", "externallyExposed", "loc:", "No incoming", "null", "INHERITS")) {
            assertFalse(page.contains(word), word + "\n" + page);
        }
    }

    /** What a reader sees: no tags, " | " between table cells, and one space between words. */
    private static String text(String html) {
        return html.substring(html.indexOf("<main"), html.indexOf("</main>")).replaceAll("</t[dh]>", " | ").replaceAll("<[^>]*>", " ")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&#39;", "'").replaceAll("\\s+", " ")
                .replace(" ,", ",").replace("( ", "(").replace(" )", ")");
    }
}
