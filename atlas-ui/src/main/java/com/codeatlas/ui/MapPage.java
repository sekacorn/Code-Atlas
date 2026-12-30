package com.codeatlas.ui;

import com.codeatlas.onboarding.StartHere;
import com.codeatlas.tools.FileLinks;
import com.codeatlas.tools.FileRole;
import com.codeatlas.tools.Views;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.codeatlas.ui.Html.esc;
import static com.codeatlas.ui.Html.urlEncode;

/**
 * The map: which part of the source code uses which other part. It has two forms. The map of a
 * folder has one box for each folder and file directly in it. The map of a file has the file in
 * the middle. Both draw only the links of {@link FileLinks}, and a list below has the same links.
 */
final class MapPage {

    static final int MOST_BOXES = 30;
    static final int MOST_ON_A_SIDE = 8;
    private static final Set<String> LINKED_LANGUAGES = Set.of("python", "java", "ada");
    private static final double MAIN_SHARE = 0.8;
    private static final String PROOF = "<p>The map shows only links that Code Atlas can prove, so some real links "
            + "can be missing.</p>";

    private final FileLinks links;
    /** The files that can have links, by path. */
    private final Map<String, Views.FileResult> files = new TreeMap<>();

    MapPage(List<Views.FileResult> all, FileLinks links) {
        this.links = links;
        all.stream().filter(MapPage::shows).forEach(f -> files.put(f.path(), f));
    }

    private static boolean shows(Views.FileResult file) {
        return LINKED_LANGUAGES.contains(file.language());
    }

    /** Whether there is a map of this file. */
    static boolean shows(List<Views.FileResult> all, String file) {
        return all.stream().anyMatch(f -> f.path().equals(file) && shows(f));
    }

    static String folderUrl(String folder) {
        return "/map?folder=" + urlEncode(folder);
    }

    static String fileUrl(String file) {
        return "/map?file=" + urlEncode(file);
    }

    // ---- folders ----

    /**
     * The folder where the main source code starts: from the root, go into a folder while it has
     * most of the files that are not tests and not examples.
     */
    String mainFolder() {
        List<String> main = files.keySet().stream()
                .filter(f -> !FileRole.isTest(f) && !FileRole.isExample(f)).toList();
        List<String> all = main.isEmpty() ? List.copyOf(files.keySet()) : main;
        String folder = "";
        while (true) {
            String current = folder;
            Map<String, Integer> sizes = new TreeMap<>();
            all.stream().filter(f -> f.startsWith(current)).map(f -> child(current, f)).filter(c -> c.endsWith("/"))
                    .forEach(c -> sizes.merge(c, 1, Integer::sum));
            String next = sizes.entrySet().stream().filter(e -> e.getValue() >= MAIN_SHARE * all.size())
                    .map(Map.Entry::getKey).findFirst().orElse(null);
            if (next == null) {
                return folder;
            }
            folder = next;
        }
    }

    /** The folder or file directly in {@code folder} that has this file. A folder ends with "/". */
    private static String child(String folder, String file) {
        int slash = file.indexOf('/', folder.length());
        return slash < 0 ? file : file.substring(0, slash + 1);
    }

    /** A folder that has only one folder and nothing else adds no information, so go to the next one. */
    private String skipSingle(String folder) {
        String current = folder;
        while (current.endsWith("/")) {
            String at = current;
            List<String> children = files.keySet().stream().filter(f -> f.startsWith(at)).map(f -> child(at, f))
                    .distinct().limit(2).toList();
            if (children.size() != 1 || !children.get(0).endsWith("/")) {
                break;
            }
            current = children.get(0);
        }
        return current;
    }

    /** @return the page, or null when no file with links is in the folder */
    String folder(String requested) {
        String folder = requested.isEmpty() || requested.endsWith("/") ? requested : requested + "/";
        Map<String, MapDrawing.Box> boxes = new TreeMap<>();
        Map<String, Integer> sizes = new TreeMap<>();
        List<Views.FileResult> inside = files.values().stream().filter(f -> f.path().startsWith(folder)).toList();
        if (inside.isEmpty()) {
            return files.isEmpty() && folder.isEmpty() ? "<h1>Map</h1>" + Html.empty("The map shows links between "
                    + "Python, Java and Ada files. This scan has none of these files.") : null;
        }
        inside.forEach(f -> sizes.merge(child(folder, f.path()), 1, Integer::sum));
        sizes.forEach((path, size) -> boxes.put(path, box(folder, path, size)));

        Map<String, Map<String, Integer>> uses = new TreeMap<>();
        for (FileLinks.Link link : links.all()) {
            if (link.from().startsWith(folder) && link.to().startsWith(folder)) {
                String from = child(folder, link.from());
                String to = child(folder, link.to());
                if (!from.equals(to)) {
                    uses.computeIfAbsent(from, k -> new TreeMap<>()).merge(to, 1, Integer::sum);
                }
            }
        }
        List<MapDrawing.Box> shown = mostLinked(boxes, uses);
        StringBuilder b = new StringBuilder("<h1>Map of ").append(esc(folder.isEmpty() ? "the repository" : folder))
                .append("</h1>").append(trail(folder, "")).append(PROOF).append(notRead(inside));
        if (shown.size() < boxes.size()) {
            b.append("<p>Shown: ").append(shown.size()).append(" of ").append(boxes.size())
                    .append(", the ones with the most links. ").append(Html.link("#list", "See the full list"))
                    .append("</p>");
        }
        b.append(new MapDrawing(shown, uses).svg("Links inside " + (folder.isEmpty() ? "the repository" : folder)));
        b.append("<p class=\"meta\">An arrow goes from the part that uses to the part that it uses. Parts on the left "
                + "use more of the others. Parts on the right are used more. Point to a box, or go to it with the Tab key, "
                + "to see its own arrows. Select a box to open its map.</p>");
        return b.append(list(shown, boxes, uses)).toString();
    }

    private MapDrawing.Box box(String folder, String path, int size) {
        boolean isFolder = path.endsWith("/");
        String target = isFolder ? skipSingle(path) : path;
        String name = target.substring(folder.length());
        String first = isFolder ? files.keySet().stream().filter(f -> f.startsWith(path)).findFirst().orElse(path) : path;
        String label = FileRole.isTest(first) ? "test" : FileRole.isExample(first) ? "example" : "";
        String detail = isFolder ? String.format(Locale.ROOT, "%,d %s", size, size == 1 ? "file" : "files") : "file";
        return new MapDrawing.Box(path, name, label.isEmpty() ? detail : detail + ", " + label,
                isFolder ? folderUrl(target) : fileUrl(path));
    }

    /** At most {@link #MOST_BOXES} boxes: the ones that have links to the most other boxes. */
    private static List<MapDrawing.Box> mostLinked(Map<String, MapDrawing.Box> boxes,
                                                   Map<String, Map<String, Integer>> uses) {
        Map<String, Integer> degree = new HashMap<>();
        uses.forEach((from, targets) -> targets.keySet().forEach(to -> {
            degree.merge(from, 1, Integer::sum);
            degree.merge(to, 1, Integer::sum);
        }));
        return boxes.values().stream()
                .sorted(Comparator.comparing((MapDrawing.Box b) -> -degree.getOrDefault(b.id(), 0))
                        .thenComparing(MapDrawing.Box::id))
                .limit(MOST_BOXES).sorted(Comparator.comparing(MapDrawing.Box::id)).toList();
    }

    /** The folders above the open folder or file, as links. The last part is not a link. */
    private static String trail(String folder, String file) {
        if (folder.isEmpty() && file.isEmpty()) {
            return "";
        }
        StringBuilder b = new StringBuilder("<nav class=\"trail\" aria-label=\"Folders\">");
        b.append(Html.link(folderUrl(""), "repository"));
        for (int slash = folder.indexOf('/'); slash >= 0; slash = folder.indexOf('/', slash + 1)) {
            String part = folder.substring(folder.lastIndexOf('/', slash - 1) + 1, slash);
            b.append(" / ").append(file.isEmpty() && slash == folder.length() - 1 ? current(part)
                    : Html.link(folderUrl(folder.substring(0, slash + 1)), part));
        }
        return b.append(file.isEmpty() ? "" : " / " + current(file)).append("</nav>").toString();
    }

    private static String current(String name) {
        return "<span aria-current=\"true\">" + esc(name) + "</span>";
    }

    private static String notRead(List<Views.FileResult> inside) {
        long missing = inside.stream().filter(f -> !f.status().equals("ANALYZED")).count();
        return missing == 0 ? "" : "<p>Code Atlas did not read " + String.format(Locale.ROOT, "%,d of %,d",
                missing, inside.size()) + " files here, so their links are missing.</p>";
    }

    /** The same links as text, for the keyboard and for a screen reader. Then the boxes that are not on the map. */
    private static String list(List<MapDrawing.Box> shown, Map<String, MapDrawing.Box> boxes,
                               Map<String, Map<String, Integer>> uses) {
        Set<String> ids = shown.stream().map(MapDrawing.Box::id).collect(Collectors.toSet());
        Function<MapDrawing.Box, String> item = box -> {
            List<String> targets = uses.getOrDefault(box.id(), Map.of()).keySet().stream()
                    .filter(to -> ids.contains(box.id()) == ids.contains(to) || !ids.contains(box.id()))
                    .map(to -> Html.link(boxes.get(to).href(), boxes.get(to).name())).toList();
            return "<li>" + Html.link(box.href(), box.name()) + " <span class=\"meta\">" + esc(box.detail()) + "</span>"
                    + (targets.isEmpty() ? "" : "<br>uses " + String.join(", ", targets)) + "</li>";
        };
        StringBuilder b = new StringBuilder("<h2 id=\"list\">The same links as a list</h2><ul class=\"plain\">");
        shown.forEach(box -> b.append(item.apply(box)));
        b.append("</ul>");
        List<MapDrawing.Box> hidden = boxes.values().stream().filter(box -> !ids.contains(box.id())).toList();
        if (!hidden.isEmpty()) {
            b.append("<h2>Not on the map: ").append(hidden.size()).append("</h2><ul class=\"plain\">");
            hidden.forEach(box -> b.append(item.apply(box)));
            b.append("</ul>");
        }
        return b.toString();
    }

    // ---- one file ----

    /** @return the page, or null when there is no such file */
    String file(String path) {
        Views.FileResult file = files.get(path);
        if (file == null) {
            return null;
        }
        List<String> users = byImportance(links.usedBy(path).stream().map(FileLinks.Link::from).toList());
        List<String> used = byImportance(links.uses(path).stream().map(FileLinks.Link::to).toList());
        StringBuilder b = new StringBuilder("<h1>Map of ").append(esc(FilePage.name(path))).append("</h1>")
                .append(trail(path.substring(0, path.lastIndexOf('/') + 1), FilePage.name(path)))
                .append("<p>").append(Html.fileLink(path, "Open the page of this file")).append("</p>").append(PROOF)
                .append(notRead(List.of(file)));
        b.append(limited(users.size(), "files that use this file", path, "used-by"))
                .append(limited(used.size(), "files that this file uses", path, "uses"));
        b.append(MapDrawing.around(fileBox(path), first(users), first(used)));
        b.append("<p class=\"meta\">An arrow goes from the file that uses to the file that it uses. Select a box to put "
                + "that file in the middle. Select the box in the middle to open the page of the file.</p>");
        return b.append("<h2 id=\"list\">The same links as a list</h2>")
                .append(side("Uses this file", first(users))).append(side("This file uses", first(used))).toString();
    }

    /** Source files first, then tests and examples. */
    private static List<String> byImportance(List<String> paths) {
        return paths.stream().sorted(Comparator.comparing((String f) -> FileRole.isTest(f) || FileRole.isExample(f))
                .thenComparing(Comparator.naturalOrder())).toList();
    }

    private static List<MapDrawing.Box> first(List<String> paths) {
        return paths.stream().limit(MOST_ON_A_SIDE).map(MapPage::fileBox).toList();
    }

    private static MapDrawing.Box fileBox(String path) {
        String folder = path.substring(0, path.lastIndexOf('/') + 1);
        String label = FileRole.isTest(path) ? "test, " : FileRole.isExample(path) ? "example, " : "";
        return new MapDrawing.Box(path, FilePage.name(path), label + (folder.isEmpty() ? "repository" : folder),
                fileUrl(path));
    }

    private static String limited(int size, String what, String path, String part) {
        return size <= MOST_ON_A_SIDE ? "" : "<p>Shown: " + MOST_ON_A_SIDE + " of " + size + " " + what + ". "
                + Html.link("/file?path=" + urlEncode(path) + "#" + part, "See the full list") + "</p>";
    }

    private static String side(String title, List<MapDrawing.Box> boxes) {
        List<String> items = new ArrayList<>();
        boxes.forEach(b -> items.add("<li>" + Html.fileLink(b.id(), b.id()) + "</li>"));
        return "<h3>" + esc(title) + "</h3>" + (items.isEmpty() ? "<p>Code Atlas can prove no link here.</p>"
                : "<ul class=\"plain\">" + String.join("", items) + "</ul>");
    }
}
