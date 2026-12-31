package com.codeatlas.ui;

import com.codeatlas.analysis.AnalysisCoverage;
import com.codeatlas.core.CodeAtlasPipeline;
import com.codeatlas.core.PipelineConfig;
import com.codeatlas.core.SavedScanCoverage;
import com.codeatlas.onboarding.OnboardingService;
import com.codeatlas.onboarding.ScanStatus;
import com.codeatlas.onboarding.StartHere;
import com.codeatlas.onboarding.model.OnboardingOptions;
import com.codeatlas.onboarding.model.OnboardingResult;
import com.codeatlas.onboarding.model.ReadingRecommendation;
import com.codeatlas.tools.AtlasToolApi;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The explorer end to end: it answers over loopback, renders the model, and holds
 * its read-only and offline guarantees.
 */
class ExplorerServerTest {

    @TempDir
    static Path work;
    static AtlasToolApi api;
    static ExplorerServer server;
    static OnboardingResult onboarding;
    static HttpClient client;

    @BeforeAll
    static void startOnce() throws IOException {
        Path repo = work.resolve("repo");
        Files.createDirectories(repo.resolve("db"));
        Files.createDirectories(repo.resolve("src/com/example"));
        Files.writeString(repo.resolve("db/schema.sql"),
                "CREATE TABLE customer (id BIGINT PRIMARY KEY, name VARCHAR(255));\n");
        Files.writeString(repo.resolve("src/com/example/CustomerDao.java"), """
                package com.example;

                public class CustomerDao {
                    public String findName(long id) {
                        String sql = "SELECT name FROM customer WHERE id = ?";
                        return run(sql);
                    }
                    private String run(String s) { return s; }
                }
                """);
        Path index = work.resolve("index").resolve("atlas");
        Files.createDirectories(index.getParent());
        CodeAtlasPipeline.withDiscoveredParsers()
                .run(repo, PipelineConfig.builder().indexPath(index).build());

        api = AtlasToolApi.open(index);
        AnalysisCoverage coverage = SavedScanCoverage.of(index);
        onboarding = new OnboardingService(api, OnboardingOptions.forRepository("repo", "test"), coverage).run();
        server = server(() -> onboarding);
        server.start();
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    private static ExplorerServer server(Supplier<OnboardingResult> onboarding) {
        return new ExplorerServer(api, "repo", 0, ExplorerServer.noGraphs("no graphs in this test"), onboarding);
    }

    @AfterAll
    static void stop() {
        if (server != null) {
            server.close();
        }
        if (api != null) {
            api.close();
        }
    }

    private HttpResponse<String> get(String path) throws Exception {
        return get(server, path);
    }

    private static HttpResponse<String> get(ExplorerServer server, String path) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    /** A client that shows the redirect itself rather than following it. */
    private HttpClient noRedirect() {
        return HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(5)).build();
    }

    @Test
    void overviewRenders() throws Exception {
        HttpResponse<String> r = get("/overview");
        assertEquals(200, r.statusCode());
        assertTrue(r.body().contains("<h1>Overview</h1>"));
        assertTrue(r.body().contains("Search entities"), "the search box is always available");
    }

    @Test
    void searchFindsAnEntityAndLinksToIt() throws Exception {
        HttpResponse<String> r = get("/search?q=CustomerDao");
        assertEquals(200, r.statusCode());
        assertTrue(r.body().contains("com.example.CustomerDao"), r.body());
        assertTrue(r.body().contains("/entity?id="), "results link through to the entity page");
    }

    @Test
    void entityPageShowsFactsAndNavigableRelationships() throws Exception {
        HttpResponse<String> r = get("/entity?id="
                + Html.urlEncode("java:method:com.example.CustomerDao#findName(long)"));
        assertEquals(200, r.statusCode());
        String body = r.body();
        assertTrue(body.contains("findName"));
        assertTrue(body.contains("What it uses"), "its outgoing edges are listed");
        // The SQL lineage edge is reachable by clicking, which is the whole point.
        assertTrue(body.contains("/entity?id=sql%3Atable%3Acustomer")
                || body.contains("sql:table:customer"), "the table it reads is navigable");
    }

    @Test
    void lineagePageTracesFromAnEntity() throws Exception {
        HttpResponse<String> r = get("/lineage?id="
                + Html.urlEncode("sql:table:customer") + "&dir=upstream");
        assertEquals(200, r.statusCode());
        assertTrue(r.body().contains("Lineage upstream"));
    }

    @Test
    void analysisPagesRender() throws Exception {
        assertEquals(200, get("/dead-code").statusCode());
        assertEquals(200, get("/complexity").statusCode());
        assertEquals(200, get("/unresolved").statusCode());
    }

    @Test
    void graphPageProvidesInteractiveViewerControls() throws Exception {
        HttpResponse<String> r = get("/graph?type=architecture");
        assertEquals(200, r.statusCode());
        String body = r.body();
        assertTrue(body.contains("data-graph-viewer"), "graph page has a viewer container");
        assertTrue(body.contains(".graph-shell:not(.live) .graph-toolbar{display:none;}"), "no buttons without the script");
        assertTrue(body.contains("data-graph-action=\"zoom-in\""), "zoom-in control is rendered");
        assertTrue(body.contains("data-graph-action=\"zoom-out\""), "zoom-out control is rendered");
        assertTrue(body.contains("data-graph-action=\"reset\""), "reset control is rendered");
        assertTrue(body.contains("stage.addEventListener('wheel'"), "mouse wheel zoom is wired");
        assertTrue(body.contains("stage.addEventListener('pointerdown'"), "drag panning is wired");
        assertTrue(body.contains("viewBox"), "the viewer changes the SVG viewport");
    }

    @Test
    void unknownEntityAndUnknownPageAreHandledNotCrashed() throws Exception {
        HttpResponse<String> missing = get("/entity?id=java:type:does.not.Exist");
        assertEquals(200, missing.statusCode());
        assertTrue(missing.body().contains("Not found"));
        assertEquals(404, get("/nope").statusCode());
        assertEquals(404, get("/map?folder=no/such/folder").statusCode());
        assertEquals(404, get("/map?file=../../etc/passwd").statusCode());
    }

    // ---- start here ----

    @Test
    void startHereShowsTheReadingOrderOfTheOnboardingReport() throws Exception {
        String body = get("/").body();
        int from = body.indexOf("<h1>repo</h1>");
        assertTrue(from > 0);
        assertFalse(onboarding.readingOrder().isEmpty());
        for (ReadingRecommendation r : onboarding.readingOrder()) {
            int next = body.indexOf("<li value=\"" + r.order() + "\">", from);
            assertTrue(next > from, "step " + r.order() + " comes after the one before it");
            assertTrue(body.startsWith(Html.esc(r.displayName()), body.indexOf("\">",
                    body.indexOf("<a ", next)) + 2), r.displayName());
            from = next;
        }
    }

    @Test
    void theNameTheStatusAndThePathComeBeforeEverythingElse() throws Exception {
        String main = between(get("/").body(), "<main", "</main>");
        int[] at = {main.indexOf("<h1>"), main.indexOf("The only Java file was read. No file failed."),
            main.indexOf("of references are linked"), main.indexOf("Reading path"), main.indexOf("About this project")};
        for (int i = 1; i < at.length; i++) {
            assertTrue(at[i] > at[i - 1], "part " + i + " of " + main);
        }
        assertFalse(main.matches("(?s).*\\b(PARTIAL|POOR|HEALTHY)\\b.*"));
        assertFalse(get("/").body().contains("http-equiv=\"refresh\""), "a finished page does not load itself again");
    }

    @Test
    void aLongGroupShowsThreeStepsAndFoldsTheRest() {
        List<StartHere.Step> steps = IntStream.rangeClosed(5, 9).mapToObj(i -> new StartHere.Step(i, "file:a" + i,
                "a" + i, i == 6 ? "src/test/A6.java" : "", "<why>", i == 6)).toList();
        String body = page(new StartHere(onboarding.intake(), status(), List.of(new StartHere.Group("How?", steps),
                new StartHere.Group("Why?", steps.subList(0, 3))), List.of(), List.of(), List.of()));
        String shown = between(body, "<h3>How?", "<details");
        String folded = between(body, "<summary>Show all 5</summary>", "</details>");
        assertEquals(List.of(true, true, true, false, false), steps.stream()
                .map(s -> shown.contains("<li value=\"" + s.number() + "\">")).toList());
        assertTrue(folded.contains("start=\"8\"") && folded.contains("value=\"8\"") && folded.contains("value=\"9\""));
        assertEquals(1, body.split("Show all", -1).length - 1, "three steps need no fold");
        assertEquals(1, shown.split("<span class=\"chip\">test</span>", -1).length - 1);
        assertTrue(between(body, "value=\"6\"", "</li>").contains(">test</span>"));
        assertFalse(body.contains("<why>"), "text of the repository is escaped");
    }

    private static ScanStatus status() {
        return new ScanStatus(true, "<files>", "<links>", Map.of("<type>", 2), List.of("<problem>"));
    }

    private static String page(StartHere start) {
        return new Pages(api, "repo").startHere(start, new View(Theme.AUTO, Spacing.STANDARD, "/", "n"));
    }

    @Test
    void theStatusAndTheFilesAreEscapedAndCanBeEmpty() {
        String body = page(new StartHere(onboarding.intake(), status(), List.of(), List.of("<example>"),
                List.of("1", "2", "3", "4", "5", "6"), List.of("<other>")));
        assertTrue(body.contains("The scan found nothing to recommend here."));
        assertTrue(body.contains("and 1 more"));
        for (String text : List.of("files", "links", "type", "problem", "example", "other")) {
            assertTrue(body.contains("&lt;" + text + "&gt;"), text);
            assertFalse(body.contains("<" + text + ">"), text);
        }
    }

    @Test
    void whileThePathIsPreparedThePageSaysSoAndTheOtherPagesWork() throws Exception {
        CountDownLatch finish = new CountDownLatch(1);
        try (ExplorerServer slow = server(() -> {
            try {
                finish.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return onboarding;
        })) {
            slow.start();
            HttpResponse<String> waiting = get(slow, "/");
            assertEquals(200, waiting.statusCode());
            assertTrue(waiting.body().contains("Code Atlas prepares the reading path."));
            assertTrue(waiting.body().contains("<meta http-equiv=\"refresh\" content=\"3\">"));
            assertTrue(get(slow, "/overview").body().contains("<h1>Overview</h1>"));
            finish.countDown();
            assertTrue(untilReady(slow).contains("Reading path</h2>"));
        }
    }

    private static String untilReady(ExplorerServer server) throws Exception {
        String body = get(server, "/").body();
        for (int i = 0; i < 100 && body.contains("prepares the reading path"); i++) {
            Thread.sleep(50);
            body = get(server, "/").body();
        }
        return body;
    }

    @Test
    void thePageStopsLoadingItselfAgainAfterTwoMinutes() {
        View view = new View(Theme.AUTO, Spacing.STANDARD, "/", "n");
        Pages pages = new Pages(api, "repo");
        assertTrue(pages.preparing(Duration.ofSeconds(119), view).contains("http-equiv=\"refresh\""));
        String late = pages.preparing(Duration.ofSeconds(120), view);
        assertFalse(late.contains("http-equiv=\"refresh\""));
        assertTrue(late.contains("<a href=\"/\">Load this page again</a>"));
    }

    @Test
    void aFailedPreparationShowsTheReasonAndTheOtherPagesWork() throws Exception {
        try (ExplorerServer broken = server(() -> {
            throw new IllegalStateException("<broken> index");
        }); ExplorerServer full = server(() -> {
            throw new OutOfMemoryError("Java heap space");
        })) {
            broken.start();
            full.start();
            String body = get(broken, "/").body();
            assertTrue(body.contains("could not prepare the reading path"));
            assertTrue(body.contains("Reason: &lt;broken&gt; index"));
            assertFalse(body.contains("http-equiv=\"refresh\""));
            assertTrue(get(full, "/").body().contains("Java has not enough memory."));
            assertEquals(200, get(broken, "/overview").statusCode());
            assertEquals(200, get(broken, "/search?q=Dao").statusCode());
        }
    }

    @Test
    void theReadingPathLinksToThePageOfEachFile() throws Exception {
        List<String> files = StartHere.of(api, onboarding).path().stream().flatMap(g -> g.steps().stream())
                .map(StartHere.Step::file).filter(f -> !f.isEmpty()).distinct().toList();
        assertFalse(files.isEmpty());
        String body = get("/").body();
        for (String file : files) {
            String url = "/file?path=" + Html.urlEncode(file);
            assertTrue(body.contains("href=\"" + url + "\""), url);
            HttpResponse<String> page = get(url);
            assertEquals(200, page.statusCode(), url);
            assertTrue(page.body().contains("Reading path, step"), url);
        }
        HttpResponse<String> unknown = get("/file?path=" + Html.urlEncode("<script>x"));
        assertEquals(404, unknown.statusCode());
        assertFalse(unknown.body().contains("<script>x"));
    }

    // ---- page frame ----

    @ParameterizedTest
    @CsvSource({
        "/, Start here", "/overview, Overview", "/search?q=Dao, Explore", "/file?path=db/schema.sql, Explore",
        "/entity?id=sql:table:customer, Explore",
        "/lineage?id=sql:table:customer, Explore", "/map, Map", "/graph?type=call, Graph",
        "/complexity, Complexity",
        "/dead-code, Dead code", "/unresolved, Unresolved"})
    void theMenuMarksThePageThatIsOpen(String url, String label) throws Exception {
        String menu = between(get(url).body(), "<nav", "</nav>");
        assertEquals(1, menu.split("aria-current=\"page\"", -1).length - 1, "one entry is marked");
        String marked = between(menu, "aria-current=\"page\"", "</a>");
        assertTrue(marked.endsWith(label), marked);
    }

    @Test
    void theKeyboardCanSkipTheMenuAndOpenItInANarrowWindow() throws Exception {
        String body = get("/").body();
        assertTrue(body.indexOf("href=\"#content\"") < body.indexOf("<header"), "the skip link comes first");
        assertTrue(body.contains("<main id=\"content\" tabindex=\"-1\">"));
        assertTrue(body.contains("href=\"#menu\"") && body.contains("id=\"menu\" tabindex=\"-1\""),
                "the menu link needs no script");
    }

    @Test
    void everyIconIsHiddenFromAssistiveTechnology() throws Exception {
        String body = get("/").body();
        assertTrue(body.contains("<svg class=\"icon\""));
        assertEquals(body.split("<svg ", -1).length, body.split("aria-hidden=\"true\"", -1).length);
    }

    private static String between(String text, String from, String to) {
        int start = text.indexOf(from);
        return text.substring(start, text.indexOf(to, start));
    }

    // ---- guarantees ----

    @Test
    void onlyGetIsAnswered() throws Exception {
        HttpResponse<String> post = client.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/"))
                        .POST(HttpRequest.BodyPublishers.ofString("x=1")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(405, post.statusCode(), "a read-only view accepts no mutation");
    }

    @Test
    void boundToLoopbackOnly() {
        assertTrue(server.url().startsWith("http://127.0.0.1:"),
                "the explorer must never be reachable off the machine");
    }

    @Test
    void pagesAreSelfContainedWithNothingLoadedFromAnotherHost() throws Exception {
        String body = get("/").body();
        assertTrue(body.contains("<style"), "styles are inlined");
        assertTrue(body.contains("<script"), "the enhancement script is inlined");
        // The point is not "no script" but "nothing from anywhere else": no src=, no
        // href= to a stylesheet, no CDN. It must run with no network at all.
        assertFalse(body.contains("<script src"), "the script is inline, never fetched");
        assertFalse(body.contains("rel=\"stylesheet\""), "no external stylesheet");
        assertFalse(body.contains("https://"), "no external assets");
        assertFalse(body.replace("http://127.0.0.1", "").contains("http://"), "no external assets");
    }

    @Test
    void theScriptIsAuthorisedByAPerResponseNonceNotUnsafeInline() throws Exception {
        HttpResponse<String> a = get("/");
        String csp = a.headers().firstValue("Content-Security-Policy").orElse("");
        assertTrue(csp.contains("script-src 'nonce-"), csp);
        assertFalse(csp.contains("unsafe-inline'; script"), "scripts are not blanket-allowed");
        assertTrue(csp.contains("default-src 'none'"), csp);

        // The nonce in the header must match the one on the tag, and must not repeat.
        String nonceA = csp.replaceAll(".*script-src 'nonce-([^']+)'.*", "$1");
        assertTrue(a.body().contains("<script nonce=\"" + nonceA + "\">"), "tag carries the header's nonce");
        String nonceB = get("/").headers().firstValue("Content-Security-Policy").orElse("")
                .replaceAll(".*script-src 'nonce-([^']+)'.*", "$1");
        assertFalse(nonceA.equals(nonceB), "a nonce is never reused across responses");
    }

    // ---- theme ----

    @Test
    void themeDefaultsToAutoAndFollowsTheOperatingSystem() throws Exception {
        String body = get("/").body();
        // Auto puts no attribute on <html>, so the media query decides. (The switcher
        // links and the CSS legitimately mention data-theme, so assert on the tag.)
        assertTrue(body.contains("<html lang=\"en\">"), "Auto sets no theme attribute");
        assertTrue(body.contains("prefers-color-scheme:dark"), "and dark styling is available for it");
    }

    @Test
    void choosingAThemeSetsACookieAndReturnsToTheSamePage() throws Exception {
        HttpResponse<String> r = noRedirect().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port()
                        + "/theme?set=dark&next=" + Html.urlEncode("/search?q=Dao"))).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(302, r.statusCode());
        assertEquals("/search?q=Dao", r.headers().firstValue("Location").orElse(""));
        String cookie = r.headers().firstValue("Set-Cookie").orElse("");
        assertTrue(cookie.startsWith("atlas_theme=dark"), cookie);
        assertTrue(cookie.contains("SameSite=Strict"), cookie);
    }

    @Test
    void aChosenThemeIsAppliedServerSideSoItWorksWithoutJavaScript() throws Exception {
        HttpResponse<String> r = client.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/"))
                        .header("Cookie", "atlas_theme=dark").GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertTrue(r.body().contains("<html lang=\"en\" data-theme=\"dark\">"),
                "the server renders the choice; no script needed");
        assertTrue(r.body().contains(":root[data-theme=\"dark\"]"), "with styling that overrides the OS");
    }

    @Test
    void anUnknownOrHostileThemeCookieFallsBackToAutoAndIsNeverEchoed() throws Exception {
        HttpResponse<String> r = client.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/"))
                        .header("Cookie", "atlas_theme=\"><script>alert(1)</script>").GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, r.statusCode());
        assertFalse(r.body().contains("<script>alert(1)"), "cookie text never reaches the page");
        assertTrue(r.body().contains("<html lang=\"en\">"), "an unrecognised theme falls back to Auto");
    }

    // ---- text spacing ----

    private HttpResponse<String> getWithCookie(String path, String cookie) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path))
                .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void choosingTheSpacingSetsACookieAndReturnsToTheSamePage() throws Exception {
        HttpResponse<String> r = noRedirect().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port()
                        + "/spacing?set=wide&next=" + Html.urlEncode("/search?q=Dao"))).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(302, r.statusCode());
        assertEquals("/search?q=Dao", r.headers().firstValue("Location").orElse(""));
        assertEquals("atlas_spacing=wide; Path=/; Max-Age=31536000; SameSite=Strict; HttpOnly",
                r.headers().firstValue("Set-Cookie").orElse(""));
    }

    @Test
    void theSpacingAndTheThemeWorkTogetherOnEveryPageWithoutJavaScript() throws Exception {
        for (String page : List.of("/", "/overview", "/search?q=Dao", "/complexity", "/map", "/graph?type=call",
                "/file?path=db/schema.sql")) {
            String body = getWithCookie(page, "atlas_theme=dark; atlas_spacing=wide").body();
            assertTrue(body.contains("<html lang=\"en\" data-theme=\"dark\" data-spacing=\"wide\">"), page);
            assertTrue(body.contains(":root[data-spacing=\"wide\"]"), page);
            assertTrue(body.contains("aria-current=\"true\" data-spacing-set=\"wide\""), page);
        }
    }

    @Test
    void unknownSpacingTextFallsBackToStandardAndIsNeverEchoed() throws Exception {
        String body = getWithCookie("/", "atlas_spacing=\"><script>alert(1)</script>").body();
        assertTrue(body.contains("<html lang=\"en\">"));
        assertFalse(body.contains("alert(1)"));
        assertEquals(Spacing.STANDARD, Spacing.from(null));
    }

    @Test
    void themeReturnTargetCannotBeUsedAsAnOpenRedirect() {
        assertEquals("/", ExplorerServer.safeNext("https://evil.example/x"), "absolute URL refused");
        assertEquals("/", ExplorerServer.safeNext("//evil.example/x"), "protocol-relative refused");
        assertEquals("/", ExplorerServer.safeNext("/x\r\nSet-Cookie: a=b"), "header injection refused");
        // A browser leaves out a tab or a line end in an address, so this is "//evil.example".
        assertEquals("/", ExplorerServer.safeNext("/\t/evil.example"), "control character refused");
        assertEquals("/", ExplorerServer.safeNext("/\u0000/evil.example"), "control character refused");
        assertEquals("/", ExplorerServer.safeNext(null));
        assertEquals("/search?q=a", ExplorerServer.safeNext("/search?q=a"), "a local path is allowed");
    }

    @Test
    void hostHeaderAcceptsOnlyLoopbackNames() {
        assertTrue(ExplorerServer.allowedHost("127.0.0.1:8138"));
        assertTrue(ExplorerServer.allowedHost("localhost"));
        assertTrue(ExplorerServer.allowedHost("[::1]:8138"));
        assertFalse(ExplorerServer.allowedHost("example.test:8138"));
        assertFalse(ExplorerServer.allowedHost("127.0.0.1.example.test"));
        assertFalse(ExplorerServer.allowedHost("localhost:bad"));
        assertFalse(ExplorerServer.allowedHost(null));
    }

    @Test
    void untrustedTextFromTheModelIsEscaped() throws Exception {
        // Search text is echoed back into the form; it must never become markup.
        HttpResponse<String> r = get("/search?q=" + Html.urlEncode("<script>alert(1)</script>"));
        assertEquals(200, r.statusCode());
        assertFalse(r.body().contains("<script>alert(1)</script>"), "the payload must be escaped");
        assertTrue(r.body().contains("&lt;script&gt;"), "and shown as text");
    }

    @Test
    void responsesCarryADefensiveContentSecurityPolicy() throws Exception {
        HttpResponse<String> r = get("/");
        assertTrue(r.headers().firstValue("Content-Security-Policy").orElse("").contains("default-src 'none'"));
        assertEquals("nosniff", r.headers().firstValue("X-Content-Type-Options").orElse(""));
    }
}
