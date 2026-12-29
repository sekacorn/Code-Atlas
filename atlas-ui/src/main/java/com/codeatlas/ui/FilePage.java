package com.codeatlas.ui;

import com.codeatlas.onboarding.StartHere;
import com.codeatlas.tools.AtlasToolApi;
import com.codeatlas.tools.FileLinks;
import com.codeatlas.tools.Views;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.codeatlas.ui.Html.esc;
import static com.codeatlas.ui.Html.urlEncode;

/**
 * The page of one file. It answers three questions: what is in the file, what it uses, and
 * what uses it. The index has no source text, so the page shows names, numbers and lines.
 */
final class FilePage {

    private static final int SHOWN = 8;
    private static final int SHOWN_NAMES = 3;
    private static final Set<String> LINKED_LANGUAGES = Set.of("python", "java", "ada");
    private static final Set<String> MEMBERS = Set.of("METHOD", "CONSTRUCTOR");
    private static final Set<String> CALLABLES = Set.of("FUNCTION", "PROCEDURE", "METHOD", "CONSTRUCTOR");

    private final AtlasToolApi api;
    private final Views.FileResult file;
    private final StartHere start;

    /** @param start the reading path, or null when it is not ready */
    FilePage(AtlasToolApi api, Views.FileResult file, StartHere start) {
        this.api = api;
        this.file = file;
        this.start = start;
    }

    String body() {
        List<Views.Declaration> declared = api.getDeclarations(file.path()).value();
        FileLinks links = api.getFileLinks().value();
        return position() + "<h1>" + esc(name(file.path())) + "</h1>"
                + "<p class=\"loc\">" + esc(file.path()) + label(file.path()) + "</p>"
                + (LINKED_LANGUAGES.contains(file.language()) ? "<p>"
                        + Html.link(MapPage.fileUrl(file.path()), "Show this file on the map") + "</p>" : "")
                + "<h2>What is in this file?</h2>" + contents(declared)
                + "<h2 id=\"uses\">What does it use?</h2>" + uses(links.uses(file.path()))
                + "<h2 id=\"used-by\">What uses it?</h2>" + usedBy(links.usedBy(file.path()))
                + (LINKED_LANGUAGES.contains(file.language()) ? "<p class=\"meta\">The two lists above show only links "
                        + "that Code Atlas can prove. Some real links can be missing.</p>" : "")
                + "<h2>Complexity and line numbers</h2>" + numbers(declared)
                + "<h2>Source code</h2><p>Code Atlas does not store source code. To read it, open this file in your "
                + "editor. The path starts at the folder of the repository:</p><p><code class=\"path\">"
                + esc(file.path()) + "</code></p><p>"
                + Html.link("/entity?id=" + urlEncode("file:" + file.path()), "All recorded facts about this file")
                + "</p>";
    }

    static String name(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    private static String label(String path) {
        return StartHere.isTest(path) ? " <span class=\"chip\">test</span>"
                : StartHere.isExample(path) ? " <span class=\"chip\">example</span>" : "";
    }

    // ---- the reading path ----

    /** Where the file is in the reading path. A file with several steps has its first place only. */
    private String position() {
        Map<String, List<Integer>> steps = new LinkedHashMap<>();
        int last = 0;
        for (StartHere.Group group : start == null ? List.<StartHere.Group>of() : start.path()) {
            for (StartHere.Step s : group.steps()) {
                last = s.number();
                if (!s.file().isEmpty()) {
                    steps.computeIfAbsent(s.file(), k -> new ArrayList<>()).add(s.number());
                }
            }
        }
        StringBuilder b = new StringBuilder("<div class=\"position\">").append(Html.link("/", "Back to Start Here"));
        List<String> files = List.copyOf(steps.keySet());
        int at = files.indexOf(file.path());
        if (at >= 0) {
            List<Integer> own = steps.get(file.path());
            b.append("<span>Reading path, ").append(own.size() == 1 ? "step " : "steps ")
                    .append(own.stream().limit(SHOWN_NAMES).map(String::valueOf).collect(Collectors.joining(", ")))
                    .append(own.size() > SHOWN_NAMES ? " and more" : "").append(" of ").append(last).append("</span>");
            if (at > 0) {
                b.append("<span>Previous file: ").append(Html.fileLink(files.get(at - 1), name(files.get(at - 1))))
                        .append("</span>");
            }
            if (at + 1 < files.size()) {
                b.append("<span>Next file: ").append(Html.fileLink(files.get(at + 1), name(files.get(at + 1))))
                        .append("</span>");
            }
        }
        return b.append("</div>").toString();
    }

    // ---- what is in the file ----

    private String contents(List<Views.Declaration> declared) {
        String notRead = notRead();
        if (declared.isEmpty()) {
            return notRead.isEmpty() ? "<p>Code Atlas found no class or function in this file.</p>" : notRead;
        }
        Map<String, Long> members = declared.stream().filter(d -> MEMBERS.contains(d.kind()))
                .collect(Collectors.groupingBy(Views.Declaration::containerId, Collectors.counting()));
        List<Views.Declaration> main = declared.stream().filter(d -> !MEMBERS.contains(d.kind()))
                .sorted(Comparator.comparing((Views.Declaration d) -> !d.isPublic())
                        .thenComparing(d -> CALLABLES.contains(d.kind()))).toList();
        return notRead + "<p>It declares " + counts(declared) + ". Public names come first.</p>"
                + folded(main, SHOWN, d -> {
                    long n = members.getOrDefault(d.stableId(), 0L);
                    return Html.entityLink(d.stableId(), shown(d, false)) + " <span class=\"meta\">" + esc(word(d.kind()))
                            + (d.isPublic() ? "" : ada() ? ", no public declaration found" : ", not public") + (n == 0 ? "" : ", " + number(n, "method"))
                            + "</span>";
                });
    }

    /** An Ada body does not say which of its names the specification makes public. */
    private boolean ada() {
        return file.language().equals("ada");
    }

    private static String counts(List<Views.Declaration> declared) {
        Map<String, Integer> byWord = new LinkedHashMap<>();
        declared.stream().sorted(Comparator.comparing(d -> CALLABLES.contains(d.kind()))).forEach(d -> byWord.merge(word(d.kind()), 1, Integer::sum));
        List<String> parts = byWord.entrySet().stream().map(e -> number(e.getValue(), e.getKey())).toList();
        return parts.size() == 1 ? parts.get(0) : String.join(", ", parts.subList(0, parts.size() - 1))
                + " and " + parts.get(parts.size() - 1);
    }

    private static String word(String kind) {
        return switch (kind) {
            case "ANNOTATION" -> "annotation type";
            default -> kind.toLowerCase(Locale.ROOT).replace('_', ' ');
        };
    }

    private static String number(long n, String word) {
        return String.format(Locale.ROOT, "%,d %s", n, n == 1 ? word : word.endsWith("s") ? word + "es" : word + "s");
    }

    /** The name with its parameters, so that two methods with one name are different. */
    private static String shown(Views.Declaration d, boolean withContainer) {
        int parameters = d.qualifiedName().indexOf('(');
        return (withContainer && MEMBERS.contains(d.kind()) ? d.container() + "." : "") + d.name()
                + (parameters < 0 ? "" : d.qualifiedName().substring(parameters));
    }

    private String notRead() {
        String text = switch (file.status()) {
            case "FAILED" -> "Code Atlas could not read this file completely. The answers below can be wrong or incomplete.";
            case "UNREADABLE" -> "This file is not text, so Code Atlas did not read it.";
            case "SKIPPED" -> file.language().equals("python")
                    ? "The build of Code Atlas that made this scan cannot read Python. "
                            + "Build Code Atlas with -Ptreesitter, then scan the repository again."
                    : "Code Atlas has no parser for this type of file, so it did not read the content.";
            default -> "";
        };
        return text.isEmpty() ? "" : "<p>" + esc(text) + "</p>";
    }

    // ---- links to other files ----

    private String uses(List<FileLinks.Link> links) {
        Set<String> proven = new HashSet<>();
        links.forEach(l -> l.reasons().forEach(r -> proven.add(r.name())));
        List<String> others = api.getImports("file:" + file.path(), Integer.MAX_VALUE).value().stream()
                .map(Views.ImportView::importedName).distinct().filter(n -> !proven.contains(n)).toList();
        String list = links.isEmpty() ? none("Code Atlas can prove no use of another file in this repository.")
                : "<p>It uses " + number(links.size(), "file") + " of this repository:</p>"
                        + folded(links, SHOWN, l -> link(l, l.to()));
        return others.isEmpty() ? list : list + "<details><summary>" + number(others.size(), "other imported name")
                + "</summary><p>For these names, Code Atlas can prove no file in this repository. Most of them "
                + "usually come from libraries.</p><ul>" + others.stream()
                        .map(n -> "<li><code>" + esc(n) + "</code></li>").collect(Collectors.joining()) + "</ul></details>";
    }

    private String usedBy(List<FileLinks.Link> links) {
        List<FileLinks.Link> sorted = links.stream().sorted(Comparator.comparing((FileLinks.Link l) ->
                StartHere.isTest(l.from()) || StartHere.isExample(l.from()))).toList();
        return links.isEmpty() ? none("Code Atlas can prove no other file that uses it.")
                : "<p>" + number(links.size(), "file") + (links.size() == 1 ? " uses it:</p>" : " use it:</p>")
                        + folded(sorted, SHOWN, l -> link(l, l.from()));
    }

    private String none(String text) {
        return "<p>" + (LINKED_LANGUAGES.contains(file.language()) ? text
                : "Code Atlas can prove links only between Python, Java and Ada files.") + "</p>";
    }

    private static String link(FileLinks.Link link, String other) {
        return Html.fileLink(other, other) + label(other) + " <span class=\"meta\">" + esc(why(link)) + "</span>";
    }

    /** Why there is a link, for example "imports echo, style (line 28)". */
    static String why(FileLinks.Link link) {
        FileLinks.Reason first = link.reasons().get(0);
        List<String> names = link.reasons().stream().map(r -> r.name().substring(r.name().lastIndexOf('.') + 1))
                .distinct().toList();
        String listed = String.join(", ", names.stream().limit(SHOWN_NAMES).toList())
                + (names.size() > SHOWN_NAMES ? " and " + (names.size() - SHOWN_NAMES) + " more" : "");
        return switch (first.kind()) {
            case IMPORT -> "imports " + listed + (first.line() > 0 ? " (line " + first.line() + ")" : "");
            case SAME_PACKAGE -> "names " + listed + " from the same package";
            case SPECIFICATION -> "the package body uses its specification";
        };
    }

    // ---- numbers ----

    private String numbers(List<Views.Declaration> declared) {
        if (declared.isEmpty()) {
            return "<p>There are no numbers for this file.</p>";
        }
        StringBuilder b = new StringBuilder();
        declared.stream().max(Comparator.comparingInt(Views.Declaration::complexity)
                        .thenComparing(Views.Declaration::startLine, Comparator.reverseOrder()))
                .filter(d -> d.complexity() > 0).ifPresent(d -> b.append("<p>The highest complexity is ")
                        .append(d.complexity()).append(", in ").append(Html.entityLink(d.stableId(), shown(d, true)))
                        .append(". A higher number means more branches to understand and test.</p>"));
        String rows = declared.stream().map(d -> "<tr><td>" + Html.entityLink(d.stableId(), shown(d, true)) + "</td><td>"
                + esc(word(d.kind())) + "</td><td>" + (d.isPublic() ? "yes" : ada() ? "not found" : "no") + "</td><td>"
                + (d.complexity() == 0 ? "not measured" : String.valueOf(d.complexity())) + "</td><td>"
                + (d.startLine() == 0 ? "unknown" : d.startLine() + (d.endLine() == 0 ? "" : " to " + d.endLine()))
                + "</td></tr>").collect(Collectors.joining());
        String table = "<table><thead><tr><th scope=\"col\">Name</th><th scope=\"col\">Kind</th><th scope=\"col\">Public</th>"
                + "<th scope=\"col\">Complexity</th><th scope=\"col\">Lines</th></tr></thead><tbody>" + rows + "</tbody></table>";
        return b + (declared.size() <= 2 * SHOWN ? table
                : "<details><summary>Show all " + declared.size() + "</summary>" + table + "</details>");
    }

    /** The first items as a list, and the rest behind "Show all". */
    static <T> String folded(List<T> items, int shown, Function<T, String> item) {
        String first = items.stream().limit(shown).map(i -> "<li>" + item.apply(i) + "</li>").collect(Collectors.joining());
        String rest = items.stream().skip(shown).map(i -> "<li>" + item.apply(i) + "</li>").collect(Collectors.joining());
        return "<ul class=\"plain\">" + first + "</ul>" + (rest.isEmpty() ? "" : "<details><summary>Show all "
                + items.size() + "</summary><ul class=\"plain\">" + rest + "</ul></details>");
    }
}
