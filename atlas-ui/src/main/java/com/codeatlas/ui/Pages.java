package com.codeatlas.ui;

import com.codeatlas.analysis.ComplexityHotspot;
import com.codeatlas.analysis.DeadCodeCandidate;
import com.codeatlas.analysis.lineage.LineageQuery;
import com.codeatlas.analysis.lineage.LineageResult;
import com.codeatlas.onboarding.ScanStatus;
import com.codeatlas.onboarding.StartHere;
import com.codeatlas.onboarding.model.RepositoryIntake;
import com.codeatlas.tools.AtlasToolApi;
import com.codeatlas.tools.ToolResult;
import com.codeatlas.tools.Views;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.codeatlas.ui.Html.entityLink;
import static com.codeatlas.ui.Html.esc;
import static com.codeatlas.ui.Html.row;
import static com.codeatlas.ui.Html.urlEncode;

/**
 * The explorer's pages, rendered from the read-only tool API.
 *
 * <p>Every page is a view of facts the index already holds. The explorer computes
 * no analysis of its own and can write nothing. A page says when the scan found nothing,
 * because an empty space can look like "none exist".
 */
final class Pages {

    private static final int LIMIT = 100;
    private static final int SHOWN_NAMES = 10;
    private static final String PYTHON_DEAD_CODE = "<p><span class=\"chip\">experimental</span>Results for Python are "
            + "experimental. Do not remove Python code because of a result here.</p>";

    private final AtlasToolApi api;
    private final String repository;

    Pages(AtlasToolApi api, String repository) {
        this.api = api;
        this.repository = repository;
    }

    private String page(String title, String body, View view) {
        return Html.page(title, repository, api.scanId(), body, view);
    }

    // ---- start here ----

    private static final int SHOWN = 3;
    private static final int SHOWN_FILES = 5;
    private static final int RELOAD_SECONDS = 3;
    private static final Duration RELOAD_LIMIT = Duration.ofMinutes(2);

    /**
     * The name, the status and the reading path come first in the document. A wide window shows
     * the rest next to the path, and a narrow window shows it below.
     */
    String startHere(StartHere start, View view) {
        StringBuilder b = new StringBuilder("<h1>").append(esc(start.project().fullName())).append("</h1>");
        ScanStatus status = start.status();
        b.append("<div class=\"status").append(status.needsAttention() ? " attention\">" + Icon.WARNING.svg() : "\">")
                .append("<div><p>").append(esc(status.files())).append("</p><p class=\"meta\">")
                .append(esc(status.links())).append("</p></div></div>");
        b.append("<div class=\"start\"><section aria-labelledby=\"path\"><h2 id=\"path\">Reading path</h2>");
        if (start.path().isEmpty()) {
            b.append(Html.empty("The scan found nothing to recommend here. Use the search or the overview."));
        }
        start.path().forEach(group -> b.append(group(group)));
        b.append("</section><div class=\"beside\">").append(about(start))
                .append(files("Examples", start.examples())).append(files("Tests", start.tests()))
                .append("</div></div>");
        return page("Start here", b.toString(), view);
    }

    private static String group(StartHere.Group group) {
        List<StartHere.Step> steps = group.steps();
        StringBuilder b = new StringBuilder("<h3>").append(esc(group.question())).append("</h3>")
                .append(steps(steps.subList(0, Math.min(SHOWN, steps.size()))));
        if (steps.size() > SHOWN) {
            b.append("<details class=\"more\"><summary>Show all ").append(steps.size()).append("</summary>")
                    .append(steps(steps.subList(SHOWN, steps.size()))).append("</details>");
        }
        return b.toString();
    }

    private static String steps(List<StartHere.Step> steps) {
        StringBuilder b = new StringBuilder("<ol class=\"steps\" start=\"").append(steps.get(0).number()).append("\">");
        for (StartHere.Step s : steps) {
            b.append("<li value=\"").append(s.number()).append("\"><div><p class=\"what\">")
                    .append(!s.file().isEmpty() ? Html.fileLink(s.file(), s.name())
                            : s.targetId().isEmpty() ? esc(s.name()) : entityLink(s.targetId(), s.name()))
                    .append(s.test() ? " <span class=\"chip\">test</span>" : "").append("</p>");
            if (!s.file().isEmpty() && !s.file().equals(s.name())) {
                b.append("<p class=\"loc\">").append(esc(s.file())).append("</p>");
            }
            b.append("<p class=\"meta\">").append(esc(s.reason())).append("</p></div></li>");
        }
        return b.append("</ol>").toString();
    }

    private static String about(StartHere start) {
        RepositoryIntake p = start.project();
        StringBuilder b = new StringBuilder("<section class=\"card\"><h2>About this project</h2>");
        if (!p.project().purpose().isEmpty()) {
            b.append("<p>").append(esc(p.project().purpose())).append("</p>");
        }
        b.append("<dl>").append(fact("Languages", String.join(", ",
                        p.languages().stream().filter(l -> !l.equals("unknown")).toList())))
                .append(fact("Build", String.join(", ", p.buildSystems())))
                .append(fact("Files", String.format(Locale.ROOT, "%,d", p.totalFiles()))).append("</dl>");
        start.notShown().forEach(line -> b.append("<p class=\"meta\">").append(esc(line)).append("</p>"));
        ScanStatus status = start.status();
        if (!status.notAnalyzed().isEmpty() || !status.problems().isEmpty()) {
            b.append("<details><summary>Files that were not analyzed</summary>");
            status.problems().forEach(line -> b.append("<p>").append(esc(line)).append("</p>"));
            if (!status.notAnalyzed().isEmpty()) {
                b.append("<p>Code Atlas has no parser for these files, or they are not text:</p><ul>");
                status.notAnalyzed().forEach((type, n) -> b.append("<li>").append(esc(type)).append(": ")
                        .append(String.format(Locale.ROOT, "%,d", n)).append("</li>"));
                b.append("</ul>");
            }
            b.append("</details>");
        }
        return b.append("</section>").toString();
    }

    private static String fact(String label, String value) {
        return value.isEmpty() ? "" : "<dt>" + esc(label) + "</dt><dd>" + esc(value) + "</dd>";
    }

    private static String files(String title, List<String> files) {
        if (files.isEmpty()) {
            return "";
        }
        StringBuilder b = new StringBuilder("<section class=\"card\"><h2>").append(esc(title)).append("</h2><ul>");
        files.stream().limit(SHOWN_FILES)
                .forEach(f -> b.append("<li>").append(entityLink("file:" + f, f)).append("</li>"));
        int more = files.size() - SHOWN_FILES;
        return b.append("</ul>").append(more > 0
                ? "<p class=\"meta\">and " + String.format(Locale.ROOT, "%,d", more) + " more</p>" : "")
                .append("</section>").toString();
    }

    /** The page loads itself again, but only for a limited time. After that the reader decides. */
    String preparing(Duration elapsed, View view) {
        boolean reload = elapsed.compareTo(RELOAD_LIMIT) < 0;
        String body = "<h1>" + esc(repository) + "</h1><p>Code Atlas prepares the reading path. "
                + "A large repository can take some seconds.</p><p>" + (reload
                ? "This page loads itself again every " + RELOAD_SECONDS + " seconds, for at most "
                        + RELOAD_LIMIT.toMinutes() + " minutes."
                : "This takes longer than usual, so this page does not load itself again.")
                + "</p><p>" + Html.link("/", "Load this page again") + "</p><p>All other pages are ready. You can start with the "
                + Html.link("/overview", "overview") + ".</p>";
        return Html.page("Start here", repository, api.scanId(), body, reload ? RELOAD_SECONDS : 0, view);
    }

    String notPrepared(Throwable reason, View view) {
        String text = reason instanceof OutOfMemoryError
                ? "Java has not enough memory. Stop the explorer and start it with more, for example java -Xmx2g."
                : reason.getMessage() == null ? reason.getClass().getSimpleName() : reason.getMessage();
        return page("Start here", "<h1>" + esc(repository) + "</h1><div class=\"status attention\">" + Icon.WARNING.svg()
                + "<div><p>Code Atlas could not prepare the reading path.</p><p class=\"meta\">Reason: " + esc(text)
                + "</p></div></div><p>All other pages work. You can start with the "
                + Html.link("/overview", "overview") + ".</p>", view);
    }

    // ---- overview ----

    String overview(View view) {
        Views.RepositorySummaryView s = api.getRepositorySummary().value();
        boolean python = s.filesByLanguage().containsKey("python");
        StringBuilder b = new StringBuilder("<h1>Overview</h1><p>These numbers come from the saved scan. For an order "
                + "to read the code, open " + Html.link("/", "Start here") + ".</p><div class=\"grid\">");
        b.append(stat(s.totalFiles(), "files", ""));
        b.append(stat(s.codeLines(), "lines of code", ""));
        b.append(stat(s.endpoints().size(), "endpoints", s.endpoints().isEmpty() ? "" : "#endpoints"));
        b.append(stat(s.dataStores().size(), "data stores", ""));
        b.append(stat(s.deadCodeCandidates(), "dead-code candidates" + (python ? ", experimental for Python" : ""),
                "/dead-code"));
        b.append(stat(s.unresolvedReferences(), "references that are not linked", "/unresolved"));
        b.append("</div>");

        b.append("<h2>Files by language</h2><table class=\"short\">");
        s.filesByLanguage().forEach((lang, n) -> b.append(row(lang, number(n))));
        b.append("</table>");

        b.append("<h2>What the scan found</h2><table class=\"short\">");
        s.entityCounts().forEach((kind, n) -> b.append("<tr><th scope=\"row\">")
                .append(Html.link("/search?kind=" + urlEncode(kind), Html.word(kind))).append("</th><td>")
                .append(number(n)).append("</td></tr>"));
        b.append("</table>");

        if (!s.endpoints().isEmpty()) {
            b.append("<h2 id=\"endpoints\">Endpoints</h2>").append(FilePage.folded(s.endpoints(), SHOWN_NAMES, Html::esc));
        }
        return page("Overview", b.toString(), view);
    }

    private static String stat(long value, String label, String href) {
        return "<div class=\"stat\"><b>" + number(value) + "</b><span>"
                + (href.isEmpty() ? esc(label) : Html.link(href, label)) + "</span></div>";
    }

    private static String number(long n) {
        return String.format(Locale.ROOT, "%,d", n);
    }

    /** Says how many results the page leaves out. */
    private static String shown(ToolResult<? extends List<?>> r) {
        return r.truncated() ? "<p>Shown: the first " + number(r.value().size()) + " of " + number(r.totalMatches())
                + ".</p>" : "";
    }

    // ---- search ----

    String search(String q, String kind, String language, View view) {
        StringBuilder b = new StringBuilder("<h1>Search</h1><p>Find files, classes, functions and other names.</p>");
        b.append("<form class=\"card\" action=\"/search\" method=\"get\">")
                .append(field("search", "q", "Name", q, "")).append(field("text", "kind", "Kind", kind, "CLASS"))
                .append(field("text", "language", "Language", language, "java"))
                .append("<button type=\"submit\">Search</button></form>");

        if (q.isBlank() && kind.isBlank() && language.isBlank()) {
            b.append(Html.empty("Type a name, a kind or a language. One of them is enough."));
            return page("Search", b.toString(), view);
        }
        ToolResult<List<Views.EntityView>> r = api.searchEntities(q,
                kind.isBlank() ? null : kind, language.isBlank() ? null : language, LIMIT);
        List<Views.EntityView> hits = r.value();
        if (hits.isEmpty()) {
            b.append(Html.empty("The scan has no such name."));
            return page("Search", b.toString(), view);
        }
        b.append(r.truncated() ? shown(r) : "<p>" + number(hits.size()) + (hits.size() == 1 ? " result.</p>" : " results.</p>"));
        b.append(Html.filterBox("results", "Filter these results"));
        b.append(tableHead("results", "Kind", "Name", "Where"));
        for (Views.EntityView e : hits) {
            b.append("<tr><td>").append(Html.chip(Html.word(e.kind()))).append("</td>")
                    .append("<td>").append(entityLink(e.stableId(), e.qualifiedName())).append("</td>")
                    .append("<td>").append(Html.place(e.location())).append("</td></tr>");
        }
        b.append("</tbody></table>");
        return page("Search", b.toString(), view);
    }

    private static String field(String type, String name, String label, String value, String example) {
        return "<label>" + esc(label) + " <input type=\"" + type + "\" name=\"" + name + "\" value=\"" + esc(value) + "\""
                + (example.isEmpty() ? "" : " placeholder=\"for example " + esc(example) + "\"") + "></label> ";
    }

    private static String tableHead(String id, String... columns) {
        StringBuilder b = new StringBuilder("<table id=\"").append(id).append("\"><thead><tr>");
        for (String column : columns) {
            b.append("<th scope=\"col\">").append(esc(column)).append("</th>");
        }
        return b.append("</tr></thead><tbody>").toString();
    }

    // ---- file ----

    String file(String path, StartHere start, View view) {
        Views.FileResult file = api.getFileResults().value().stream().filter(f -> f.path().equals(path))
                .findFirst().orElse(null);
        return file == null ? null : page(FilePage.name(path), new FilePage(api, file, start).body(), view);
    }

    // ---- map ----

    /** The map of a file or a folder. Without a request, it is the folder of the main source code. */
    String map(String folder, String file, View view) {
        MapPage map = new MapPage(api.getFileResults().value(), api.getFileLinks().value());
        String body = file != null ? map.file(file) : map.folder(folder != null ? folder : map.mainFolder());
        return body == null ? null : page("Map", body, view);
    }

    // ---- entity ----

    String entity(String id, View view) {
        Views.EntityView e = api.getEntity(id).value().orElse(null);
        if (e == null) {
            return page("Not found", "<h1>Not found</h1>"
                    + Html.empty("This scan has nothing with the stable id '" + id + "'."), view);
        }
        StringBuilder b = new StringBuilder("<h1>" + esc(e.name()) + "</h1><p>" + Html.chip(Html.word(e.kind()))
                + (e.location().isBlank() ? "The scan has no place in a file for it." : Html.place(e.location())) + "</p>");
        b.append("<table>");
        b.append(row("Full name", esc(e.qualifiedName())));
        b.append(row("Language", esc(e.language())));
        for (Map.Entry<String, String> a : e.attributes().entrySet()) {
            b.append(row(a.getKey(), esc(a.getValue())));
        }
        b.append(row("Stable id", "<span class=\"loc\">" + esc(e.stableId()) + "</span>"));
        b.append("</table>");

        Map<String, ToolResult<List<Views.NeighborView>>> all = new LinkedHashMap<>();
        all.put("Callers", api.getCallers(id, LIMIT));
        all.put("Callees", api.getCallees(id, LIMIT));
        all.put("Used by", api.getDependents(id, LIMIT));
        all.put("Uses", api.getDependencies(id, LIMIT));
        all.put("Members", api.getMembers(id, LIMIT));
        all.put("Configuration", api.getConfigurationReferences(id, LIMIT));
        List<String> none = all.entrySet().stream().filter(n -> n.getValue().value().isEmpty())
                .map(n -> n.getKey().toLowerCase(Locale.ROOT)).toList();
        if (none.size() < all.size()) {
            b.append("<p>Code Atlas made some of these links from a name alone, so a link here can be wrong. "
                    + "The page of a file and the map show only links that Code Atlas can prove.</p>");
        }
        all.forEach((title, r) -> {
            if (!r.value().isEmpty()) {
                b.append("<h2>").append(esc(title)).append("</h2>").append(shown(r)).append(neighbourList(r.value()));
            }
        });
        if (!none.isEmpty()) {
            b.append("<h2>Not found in this scan</h2><p>").append(esc(String.join(", ", none)))
                    .append(". They can still exist in the code.</p>");
        }

        ToolResult<List<Views.NeighborView>> build = api.getBuildMembership(id);
        b.append("<h2>Build module</h2>");
        if (build.value().isEmpty()) {
            b.append(Html.empty(build.note().isBlank() ? "It is not in a build module." : build.note()));
        } else {
            b.append(neighbourList(build.value()));
        }

        b.append("<h2>Data lineage</h2><p>")
                .append(Html.link("/lineage?id=" + urlEncode(id) + "&dir=upstream", "Trace upstream"))
                .append(" · ")
                .append(Html.link("/lineage?id=" + urlEncode(id) + "&dir=downstream", "Trace downstream"))
                .append("</p>");
        return page(e.name(), b.toString(), view);
    }

    private static String neighbourList(List<Views.NeighborView> all) {
        return FilePage.folded(all, SHOWN_NAMES, n -> Html.chip(Html.word(n.edge().kind()))
                + entityLink(n.entity().stableId(), n.entity().qualifiedName())
                + (n.edge().evidence().isBlank() ? "" : " <span class=\"loc\">" + esc(n.edge().evidence()) + "</span>")
                + (n.edge().inferred() ? " " + Html.chip("inferred") : "")
                + (n.edge().ambiguous() ? " " + Html.chip("ambiguous") : ""));
    }

    // ---- lineage ----

    String lineage(String id, String direction, View view) {
        Views.EntityView e = api.getEntity(id).value().orElse(null);
        if (e == null) {
            return page("Not found", "<h1>Not found</h1>"
                    + Html.empty("This scan has nothing with the stable id '" + id + "'."), view);
        }
        boolean upstream = "upstream".equalsIgnoreCase(direction);
        LineageQuery.Direction dir = upstream ? LineageQuery.Direction.UPSTREAM : LineageQuery.Direction.DOWNSTREAM;
        LineageResult r = api.traceDataLineage(new LineageQuery(id, dir, 8, true, 0.40)).value();

        StringBuilder b = new StringBuilder("<h1>Lineage " + (upstream ? "upstream" : "downstream")
                + " of " + esc(e.name()) + "</h1>");
        b.append("<p>").append(upstream ? "Where the data comes from." : "Where the data goes to.")
                .append(" A higher confidence means stronger evidence.</p><p>")
                .append(entityLink(id, e.qualifiedName())).append(" · ")
                .append(Html.link("/lineage?id=" + urlEncode(id) + "&dir=" + (upstream ? "downstream" : "upstream"),
                        "switch direction")).append("</p>");

        if (r.paths().isEmpty()) {
            b.append(Html.empty("The scan has no path here. A path can still exist in the code."));
        }
        int n = 1;
        for (LineageResult.Path p : r.paths()) {
            b.append("<div class=\"card\"><b>Path ").append(n++).append("</b> ")
                    .append(Html.chip(String.format(Locale.ROOT, "confidence %.2f", p.minConfidence()))).append("<ol>");
            for (LineageResult.Edge edge : p.edges()) {
                b.append("<li>").append(entityLink(edge.fromId(), shortId(edge.fromId())))
                        .append(' ').append(Html.chip(Html.word(edge.kind())))
                        .append(entityLink(edge.toId(), shortId(edge.toId())))
                        .append(" <span class=\"loc\">").append(esc(edge.location())).append("</span>")
                        .append(edge.inferred() ? " " + Html.chip("inferred") : "").append("</li>");
            }
            b.append("</ol></div>");
        }
        b.append("<h2>Missing parts</h2>");
        if (r.gaps().isEmpty()) {
            b.append(Html.empty("The scan found no missing part in this trace."));
        } else {
            b.append(FilePage.folded(r.gaps(), SHOWN_NAMES, g -> Html.chip(Html.word(g.kind())) + esc(g.description())));
        }
        return page("Lineage", b.toString(), view);
    }

    // ---- analysis lists ----

    private static boolean isPython(DeadCodeCandidate c) {
        return c.stableId().startsWith("python:");
    }

    String deadCode(View view) {
        ToolResult<List<DeadCodeCandidate>> r = api.findDeadCodeCandidates(LIMIT);
        List<DeadCodeCandidate> all = r.value();
        StringBuilder b = new StringBuilder("<h1>Dead-code candidates</h1>");
        b.append("<p>Code Atlas found no use of this code. This is not a proof. Frameworks, reflection and dynamic calls "
                + "can use code in ways that a scan cannot see, so examine each candidate before you remove it.</p>");
        if (all.isEmpty()) {
            return page("Dead code", b.append(Html.empty("The scan has no candidate.")).toString(), view);
        }
        if (all.stream().anyMatch(Pages::isPython)) {
            b.append(PYTHON_DEAD_CODE);
        }
        b.append(shown(r)).append(Html.filterBox("dead", "Filter candidates"))
                .append(tableHead("dead", "Confidence", "Name", "Where"));
        for (DeadCodeCandidate c : all) {
            b.append("<tr><td>").append(c.confidence()).append("%</td><td>")
                    .append(entityLink(c.stableId(), c.qualifiedName()))
                    .append(isPython(c) ? " " + Html.chip("experimental") : "").append("</td>")
                    .append("<td>").append(Html.place(String.valueOf(c.location()))).append("</td></tr>");
        }
        return page("Dead code", b.append("</tbody></table>").toString(), view);
    }

    String complexity(View view) {
        ToolResult<List<ComplexityHotspot>> r = api.getComplexity(LIMIT);
        List<ComplexityHotspot> all = r.value();
        StringBuilder b = new StringBuilder("<h1>Complexity</h1><p>The code with the most branches. A higher number means "
                + "more branches to understand and test.</p>");
        if (all.isEmpty()) {
            return page("Complexity", b.append(Html.empty("The scan has no code above the limit.")).toString(), view);
        }
        b.append(shown(r)).append(Html.filterBox("hot", "Filter this list"))
                .append(tableHead("hot", "Complexity", "Name", "Where"));
        for (ComplexityHotspot h : all) {
            b.append("<tr><td>").append(h.complexity()).append("</td><td>")
                    .append(entityLink(h.stableId(), h.qualifiedName())).append("</td><td>")
                    .append(Html.place(String.valueOf(h.location()))).append("</td></tr>");
        }
        return page("Complexity", b.append("</tbody></table>").toString(), view);
    }

    String unresolved(View view) {
        ToolResult<List<Views.UnresolvedReference>> r = api.getUnresolvedReferences(LIMIT);
        List<Views.UnresolvedReference> all = r.value();
        StringBuilder b = new StringBuilder("<h1>Unresolved references</h1>");
        b.append("<p>Code Atlas could not link these names to code in this repository. Many of them come from libraries. "
                + "If a link is missing here, it can still exist in the code.</p>");
        if (all.isEmpty()) {
            return page("Unresolved", b.append(Html.empty("The scan linked every reference.")).toString(), view);
        }
        b.append(shown(r)).append(Html.filterBox("unres", "Filter this list"))
                .append(tableHead("unres", "From", "Name", "Kind", "Where"));
        for (Views.UnresolvedReference u : all) {
            b.append("<tr><td>").append(entityLink(u.fromId(), shortId(u.fromId()))).append("</td>")
                    .append("<td>").append(esc(u.targetName())).append("</td>")
                    .append("<td>").append(Html.chip(Html.word(u.kind()))).append("</td>")
                    .append("<td>").append(Html.place(u.location())).append("</td></tr>");
        }
        return page("Unresolved", b.append("</tbody></table>").toString(), view);
    }

    private static final Map<String, String> GRAPHS = new LinkedHashMap<>();

    static {
        GRAPHS.put("architecture", "Architecture");
        GRAPHS.put("dependency", "Dependencies");
        GRAPHS.put("call", "Calls");
        GRAPHS.put("dead-code", "Dead code");
    }

    String graph(String type, String svg, View view) {
        StringBuilder b = new StringBuilder("<h1>Graph: ").append(esc(GRAPHS.getOrDefault(type, type))).append("</h1>")
                .append("<div class=\"choice graphs\" role=\"group\" aria-label=\"Graphs\">");
        GRAPHS.forEach((id, label) -> b.append("<a").append(id.equals(type) ? " class=\"on\" aria-current=\"true\"" : "")
                .append(" href=\"/graph?type=").append(id).append("\">").append(esc(label)).append("</a>"));
        b.append("</div><p>These graphs can contain links that Code Atlas made from a name alone, so a link can be wrong. ")
                .append(Html.link("/map", "The map")).append(" shows only links that Code Atlas can prove.</p>");
        if (type.equals("dead-code") && api.findDeadCodeCandidates(LIMIT).value().stream().anyMatch(Pages::isPython)) {
            b.append(PYTHON_DEAD_CODE);
        }
        b.append("<div class=\"graph-shell\" data-graph-viewer>"
                + "<div class=\"graph-toolbar\" role=\"group\" aria-label=\"Graph controls\">"
                + "<button type=\"button\" data-graph-action=\"zoom-in\" title=\"Zoom in\" aria-label=\"Zoom in\">+</button>"
                + "<button type=\"button\" data-graph-action=\"zoom-out\" title=\"Zoom out\" aria-label=\"Zoom out\">-</button>"
                + "<button type=\"button\" data-graph-action=\"reset\" title=\"Reset view\">Reset</button>"
                + "</div><div class=\"graph-stage\" tabindex=\"0\" role=\"region\" aria-label=\"Graph\">")
                .append(svg).append("</div></div>");
        return page("Graph", b.toString(), view);
    }

    String notFound(String path, View view) {
        return page("Not found", "<h1>Not found</h1>" + Html.empty("No page at '" + path + "'."), view);
    }

    private static String shortId(String id) {
        int c = id.lastIndexOf(':');
        return c >= 0 ? id.substring(c + 1) : id;
    }
}
