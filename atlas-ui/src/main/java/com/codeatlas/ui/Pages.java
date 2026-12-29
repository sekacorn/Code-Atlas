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
 * <p>Every page is a view of facts the index already holds — the explorer computes
 * no analysis of its own and can write nothing. Absences are stated ("no callers
 * within analyzed evidence") rather than left as an empty space that could be read
 * as "none exist".
 */
final class Pages {

    private static final int LIMIT = 100;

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
        StringBuilder b = new StringBuilder("<h1>Overview</h1><div class=\"grid\">");
        b.append(stat(String.valueOf(s.totalFiles()), "files"));
        b.append(stat(String.format("%,d", s.codeLines()), "lines of code"));
        b.append(stat(String.valueOf(s.endpoints().size()), "endpoints"));
        b.append(stat(String.valueOf(s.dataStores().size()), "data stores"));
        b.append(stat(String.valueOf(s.deadCodeCandidates()), "dead-code candidates"));
        b.append(stat(String.valueOf(s.unresolvedReferences()), "unresolved refs"));
        b.append("</div>");

        b.append("<h2>Languages</h2><table>");
        s.filesByLanguage().forEach((lang, n) -> b.append(row(lang, String.valueOf(n))));
        b.append("</table>");

        b.append("<h2>Entities</h2><table>");
        s.entityCounts().forEach((kind, n) -> b.append("<tr><th scope=\"row\">")
                .append("<a href=\"/search?kind=").append(urlEncode(kind)).append("\">")
                .append(esc(kind)).append("</a></th><td>").append(n).append("</td></tr>"));
        b.append("</table>");

        if (!s.endpoints().isEmpty()) {
            b.append("<h2>Endpoints</h2><ul>");
            s.endpoints().forEach(e -> b.append("<li>").append(esc(e)).append("</li>"));
            b.append("</ul>");
        }
        b.append("<p class=\"empty\">Type in the search box above to find any entity, then click "
                + "through its callers, dependencies and data lineage.</p>");
        return page("Overview", b.toString(), view);
    }

    private String stat(String value, String label) {
        return "<div class=\"stat\"><b>" + esc(value) + "</b><span>" + esc(label) + "</span></div>";
    }

    // ---- search ----

    String search(String q, String kind, String language, View view) {
        StringBuilder b = new StringBuilder("<h1>Search</h1>");
        b.append("<form class=\"card\" action=\"/search\" method=\"get\">")
                .append("<input type=\"search\" name=\"q\" value=\"").append(esc(q))
                .append("\" placeholder=\"name or qualified name\" aria-label=\"Text\"> ")
                .append("<input type=\"text\" name=\"kind\" value=\"").append(esc(kind))
                .append("\" placeholder=\"kind (e.g. CLASS)\" aria-label=\"Kind\"> ")
                .append("<input type=\"text\" name=\"language\" value=\"").append(esc(language))
                .append("\" placeholder=\"language (java/ada/sql)\" aria-label=\"Language\"> ")
                .append("<button type=\"submit\">Search</button></form>");

        if (q.isBlank() && kind.isBlank() && language.isBlank()) {
            b.append(Html.empty("Enter a name, or filter by kind or language."));
            return page("Search", b.toString(), view);
        }
        ToolResult<List<Views.EntityView>> r = api.searchEntities(q,
                kind.isBlank() ? null : kind, language.isBlank() ? null : language, LIMIT);
        List<Views.EntityView> hits = r.value();
        if (hits.isEmpty()) {
            b.append(Html.empty("Nothing matched within this scan."));
            return page("Search", b.toString(), view);
        }
        b.append("<p class=\"meta\">").append(r.totalMatches()).append(" match(es)")
                .append(r.truncated() ? ", showing the first " + LIMIT : "").append("</p>");
        b.append(Html.filterBox("results", "Filter these results…"));
        b.append("<table id=\"results\"><thead><tr><th scope=\"col\">Kind</th><th scope=\"col\">Name</th><th scope=\"col\">Where</th></tr></thead><tbody>");
        for (Views.EntityView e : hits) {
            b.append("<tr><td><span class=\"chip\">").append(esc(e.kind())).append("</span></td>")
                    .append("<td>").append(entityLink(e.stableId(), e.qualifiedName())).append("</td>")
                    .append("<td class=\"loc\">").append(esc(e.location())).append("</td></tr>");
        }
        b.append("</tbody></table>");
        return page("Search", b.toString(), view);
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
                    + Html.empty("No entity with stable id '" + id + "' in this scan."), view);
        }
        StringBuilder b = new StringBuilder("<h1><span class=\"chip\">" + esc(e.kind()) + "</span> "
                + esc(e.name()) + "</h1>");
        b.append("<table>");
        b.append(row("Qualified name", esc(e.qualifiedName())));
        b.append(row("Stable id", "<span class=\"loc\">" + esc(e.stableId()) + "</span>"));
        b.append(row("Language", esc(e.language())));
        b.append(row("Location", "<span class=\"loc\">"
                + (e.location().isBlank() ? "(no source location)"
                        : Html.fileLink(e.location().replaceFirst(":\\d+$", ""), e.location())) + "</span>"));
        b.append("</table>");

        if (!e.attributes().isEmpty()) {
            b.append("<h2>Attributes</h2><table>");
            for (Map.Entry<String, String> a : e.attributes().entrySet()) {
                b.append(row(a.getKey(), esc(a.getValue())));
            }
            b.append("</table>");
        }

        b.append(neighbours("Callers", api.getCallers(id, LIMIT)));
        b.append(neighbours("Callees", api.getCallees(id, LIMIT)));
        b.append(neighbours("Used by", api.getDependents(id, LIMIT)));
        b.append(neighbours("Uses", api.getDependencies(id, LIMIT)));
        b.append(neighbours("Members", api.getMembers(id, LIMIT)));

        ToolResult<List<Views.NeighborView>> build = api.getBuildMembership(id);
        b.append("<h2>Build module</h2>");
        if (build.value().isEmpty()) {
            b.append(Html.empty(build.note().isBlank() ? "Not inside any build module." : build.note()));
        } else {
            b.append(neighbourList(build.value()));
        }

        ToolResult<List<Views.NeighborView>> config = api.getConfigurationReferences(id, LIMIT);
        if (!config.value().isEmpty()) {
            b.append("<h2>Configuration</h2>").append(neighbourList(config.value()));
        }

        b.append("<h2>Data lineage</h2><p>")
                .append(Html.link("/lineage?id=" + urlEncode(id) + "&dir=upstream", "Trace upstream"))
                .append(" · ")
                .append(Html.link("/lineage?id=" + urlEncode(id) + "&dir=downstream", "Trace downstream"))
                .append("</p>");
        return page(e.name(), b.toString(), view);
    }

    private String neighbours(String title, ToolResult<List<Views.NeighborView>> r) {
        StringBuilder b = new StringBuilder("<h2>" + esc(title) + "</h2>");
        if (r.value().isEmpty()) {
            return b.append(Html.empty("None within analyzed evidence.")).toString();
        }
        return b.append(neighbourList(r.value())).toString();
    }

    private String neighbourList(List<Views.NeighborView> ns) {
        StringBuilder b = new StringBuilder("<ul>");
        for (Views.NeighborView n : ns) {
            b.append("<li><span class=\"chip\">").append(esc(n.edge().kind())).append("</span>")
                    .append(entityLink(n.entity().stableId(), n.entity().qualifiedName()));
            if (!n.edge().evidence().isBlank()) {
                b.append(" <span class=\"loc\">").append(esc(n.edge().evidence())).append("</span>");
            }
            if (n.edge().inferred()) {
                b.append(" <span class=\"chip\">inferred</span>");
            }
            if (n.edge().ambiguous()) {
                b.append(" <span class=\"chip\">ambiguous</span>");
            }
            b.append("</li>");
        }
        return b.append("</ul>").toString();
    }

    // ---- lineage ----

    String lineage(String id, String direction, View view) {
        Views.EntityView e = api.getEntity(id).value().orElse(null);
        if (e == null) {
            return page("Not found", "<h1>Not found</h1>" + Html.empty("No entity with id '" + id + "'."), view);
        }
        LineageQuery.Direction dir = "upstream".equalsIgnoreCase(direction)
                ? LineageQuery.Direction.UPSTREAM : LineageQuery.Direction.DOWNSTREAM;
        LineageResult r = api.traceDataLineage(new LineageQuery(id, dir, 8, true, 0.40)).value();

        StringBuilder b = new StringBuilder("<h1>Lineage " + esc(dir.name().toLowerCase())
                + " of " + esc(e.name()) + "</h1>");
        b.append("<p>").append(entityLink(id, e.qualifiedName())).append(" · ")
                .append(Html.link("/lineage?id=" + urlEncode(id) + "&dir="
                        + (dir == LineageQuery.Direction.UPSTREAM ? "downstream" : "upstream"),
                        "switch direction")).append("</p>");

        if (r.paths().isEmpty()) {
            b.append(Html.empty("No connected path within analyzed evidence."));
        }
        int n = 1;
        for (LineageResult.Path p : r.paths()) {
            b.append("<div class=\"card\"><b>Path ").append(n++).append("</b> <span class=\"chip\">")
                    .append(String.format("confidence %.2f", p.minConfidence())).append("</span><ol>");
            for (LineageResult.Edge edge : p.edges()) {
                b.append("<li>").append(entityLink(edge.fromId(), shortId(edge.fromId())))
                        .append(" <span class=\"chip\">").append(esc(edge.kind())).append("</span> ")
                        .append(entityLink(edge.toId(), shortId(edge.toId())))
                        .append(" <span class=\"loc\">").append(esc(edge.location())).append("</span>");
                if (edge.inferred()) {
                    b.append(" <span class=\"chip\">inferred</span>");
                }
                b.append("</li>");
            }
            b.append("</ol></div>");
        }
        b.append("<h2>Unresolved segments</h2>");
        if (r.gaps().isEmpty()) {
            b.append(Html.empty("None found within the selected scope."));
        } else {
            b.append("<ul>");
            r.gaps().forEach(g -> b.append("<li><span class=\"chip\">").append(esc(g.kind()))
                    .append("</span>").append(esc(g.description())).append("</li>"));
            b.append("</ul>");
        }
        return page("Lineage", b.toString(), view);
    }

    // ---- analysis lists ----

    String deadCode(View view) {
        List<DeadCodeCandidate> all = api.findDeadCodeCandidates(LIMIT).value();
        StringBuilder b = new StringBuilder("<h1>Dead-code candidates</h1>");
        b.append("<p class=\"meta\">Probable, never certain — each is a candidate for review, "
                + "not proof. Reflection, DI and dynamic invocation are blind spots.</p>");
        if (all.isEmpty()) {
            return page("Dead code", b.append(Html.empty("None reported at the default threshold.")).toString(), view);
        }
        b.append(Html.filterBox("dead", "Filter candidates…"));
        b.append("<table id=\"dead\"><thead><tr><th scope=\"col\">Confidence</th><th scope=\"col\">Entity</th><th scope=\"col\">Where</th></tr></thead><tbody>");
        for (DeadCodeCandidate c : all) {
            b.append("<tr><td>").append(c.confidence()).append("%</td><td>")
                    .append(entityLink(c.stableId(), c.qualifiedName())).append("</td>")
                    .append("<td class=\"loc\">").append(esc(String.valueOf(c.location())))
                    .append("</td></tr>");
        }
        return page("Dead code", b.append("</tbody></table>").toString(), view);
    }

    String complexity(View view) {
        List<ComplexityHotspot> all = api.getComplexity(LIMIT).value();
        StringBuilder b = new StringBuilder("<h1>Complexity hotspots</h1>");
        if (all.isEmpty()) {
            return page("Complexity", b.append(Html.empty("None above the default threshold.")).toString(), view);
        }
        b.append(Html.filterBox("hot", "Filter hotspots…"));
        b.append("<table id=\"hot\"><thead><tr><th scope=\"col\">Complexity</th><th scope=\"col\">Entity</th><th scope=\"col\">Where</th></tr></thead><tbody>");
        for (ComplexityHotspot h : all) {
            b.append("<tr><td>").append(h.complexity()).append("</td><td>").append(esc(h.qualifiedName()))
                    .append("</td><td class=\"loc\">").append(esc(String.valueOf(h.location())))
                    .append("</td></tr>");
        }
        return page("Complexity", b.append("</tbody></table>").toString(), view);
    }

    String unresolved(View view) {
        List<Views.UnresolvedReference> all = api.getUnresolvedReferences(LIMIT).value();
        StringBuilder b = new StringBuilder("<h1>Unresolved references</h1>");
        b.append("<p class=\"meta\">References the linker could not connect to a target. These are "
                + "analysis gaps — treat an absent path as unknown, not absent.</p>");
        if (all.isEmpty()) {
            return page("Unresolved", b.append(Html.empty("Everything resolved in this scan.")).toString(), view);
        }
        b.append(Html.filterBox("unres", "Filter unresolved…"));
        b.append("<table id=\"unres\"><thead><tr><th scope=\"col\">From</th><th scope=\"col\">Target</th><th scope=\"col\">Kind</th><th scope=\"col\">Where</th></tr></thead><tbody>");
        for (Views.UnresolvedReference u : all) {
            b.append("<tr><td>").append(entityLink(u.fromId(), shortId(u.fromId()))).append("</td>")
                    .append("<td>").append(esc(u.targetName())).append("</td>")
                    .append("<td><span class=\"chip\">").append(esc(u.kind())).append("</span></td>")
                    .append("<td class=\"loc\">").append(esc(u.location())).append("</td></tr>");
        }
        return page("Unresolved", b.append("</tbody></table>").toString(), view);
    }

    String graph(String type, String svg, View view) {
        String body = "<h1>Graph: " + esc(type) + "</h1><p>"
                + Html.link("/graph?type=dependency", "dependency") + " · "
                + Html.link("/graph?type=call", "call") + " · "
                + Html.link("/graph?type=dead-code", "dead-code") + " · "
                + Html.link("/graph?type=architecture", "architecture") + "</p>"
                + "<div class=\"graph-shell\" data-graph-viewer>"
                + "<div class=\"graph-toolbar\" aria-label=\"Graph controls\">"
                + "<button type=\"button\" data-graph-action=\"zoom-in\" title=\"Zoom in\" aria-label=\"Zoom in\">+</button>"
                + "<button type=\"button\" data-graph-action=\"zoom-out\" title=\"Zoom out\" aria-label=\"Zoom out\">-</button>"
                + "<button type=\"button\" data-graph-action=\"reset\" title=\"Reset view\">Reset</button>"
                + "</div><div class=\"graph-stage\" tabindex=\"0\">" + svg + "</div></div>";
        return page("Graph", body, view);
    }

    String notFound(String path, View view) {
        return page("Not found", "<h1>Not found</h1>" + Html.empty("No page at '" + path + "'."), view);
    }

    private static String shortId(String id) {
        int c = id.lastIndexOf(':');
        return c >= 0 ? id.substring(c + 1) : id;
    }
}
