package com.codeatlas.ui;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import static com.codeatlas.ui.Html.esc;

/**
 * Draws boxes and arrows as SVG. Each box is a link, so the mouse and the keyboard can use it
 * without JavaScript. The colors come from the style sheet, so the drawing follows the theme.
 */
final class MapDrawing {

    /**
     * @param name   the text in the box, which can be shortened there
     * @param detail the second line, which can be shortened too
     */
    record Box(String id, String name, String detail, String href) {
    }

    private static final int WIDTH = 220;
    private static final int HEIGHT = 48;
    private static final int GAP_X = 110;
    private static final int GAP_Y = 22;
    private static final int MARGIN = 28;
    /** Space for the arrows between two boxes of one column. It is on the right side of that column. */
    private static final int LOOP = 48;
    private static final int TITLE = 34;
    private static final int LONGEST = 24;
    private static final int SWEEPS = 4;

    private record Place(int column, int x, int y) {
    }

    private final List<Box> boxes;
    private final Map<String, Map<String, Integer>> uses;
    private final Map<String, Place> places = new HashMap<>();
    private final StringBuilder titles = new StringBuilder();
    private String selected = "";
    private int width;
    private int height;

    /** @param uses from which box to which box there is a link. Links to a box that is not here are left out. */
    MapDrawing(List<Box> boxes, Map<String, Map<String, Integer>> uses) {
        this.boxes = List.copyOf(boxes);
        this.uses = uses;
    }

    // ---- places ----

    /** One box in the middle, its users on the left, and the boxes that it uses on the right. */
    static String around(Box middle, List<Box> users, List<Box> used) {
        // A file can be on both sides, so the side is a part of the id.
        List<Box> left = users.stream().map(b -> new Box("<" + b.id(), b.name(), b.detail(), b.href())).toList();
        List<Box> right = used.stream().map(b -> new Box(">" + b.id(), b.name(), b.detail(), b.href())).toList();
        Box centre = new Box(middle.id(), middle.name(), middle.detail(), "/file?path=" + Html.urlEncode(middle.id()));
        Map<String, Map<String, Integer>> uses = new TreeMap<>();
        left.forEach(b -> uses.put(b.id(), Map.of(middle.id(), 1)));
        Map<String, Integer> targets = new TreeMap<>();
        right.forEach(b -> targets.put(b.id(), 1));
        uses.put(middle.id(), targets);
        List<Box> all = new ArrayList<>(left);
        all.add(centre);
        all.addAll(right);
        MapDrawing d = new MapDrawing(all, uses);
        d.selected = middle.id();
        d.columns(List.of(left, List.of(centre), right), TITLE);
        List<String> names = List.of("Uses this file", "Selected", "This file uses");
        for (int i = 0; i < names.size(); i++) {
            d.titles.append("<text class=\"map-title\" x=\"").append(MARGIN + i * (WIDTH + GAP_X)).append("\" y=\"")
                    .append(MARGIN).append("\">").append(names.get(i)).append("</text>");
        }
        return d.draw("Links of " + middle.name());
    }

    /** Boxes that use more of the others are on the left. Boxes without a link are in rows at the bottom. */
    String svg(String title) {
        Map<String, Integer> balance = new HashMap<>();
        Map<String, List<String>> neighbours = new HashMap<>();
        for (Box from : boxes) {
            for (Box to : boxes) {
                if (uses.getOrDefault(from.id(), Map.of()).containsKey(to.id())) {
                    balance.merge(from.id(), 1, Integer::sum);
                    balance.merge(to.id(), -1, Integer::sum);
                    neighbours.computeIfAbsent(from.id(), k -> new ArrayList<>()).add(to.id());
                    neighbours.computeIfAbsent(to.id(), k -> new ArrayList<>()).add(from.id());
                }
            }
        }
        List<Box> linked = boxes.stream().filter(b -> neighbours.containsKey(b.id()))
                .sorted(Comparator.comparing((Box b) -> -balance.get(b.id())).thenComparing(Box::id)).toList();
        List<Box> alone = boxes.stream().filter(b -> !neighbours.containsKey(b.id())).toList();
        int count = linked.size() <= 4 ? 2 : 3;
        List<List<Box>> columns = new ArrayList<>();
        for (int c = 0; c < count; c++) {
            columns.add(new ArrayList<>(linked.subList(c * linked.size() / count, (c + 1) * linked.size() / count)));
        }
        for (int sweep = 0; sweep < SWEEPS; sweep++) {
            columns(columns, 0);
            for (List<Box> column : columns) {
                Map<String, Double> middle = new HashMap<>();
                column.forEach(b -> middle.put(b.id(), neighbours.get(b.id()).stream()
                        .mapToInt(n -> places.get(n).y()).average().orElse(0)));
                column.sort(Comparator.comparing((Box b) -> middle.get(b.id())).thenComparing(Box::id));
            }
        }
        columns(columns, 0);
        rows(alone);
        return draw(title);
    }

    private void columns(List<List<Box>> columns, int top) {
        int most = columns.stream().mapToInt(List::size).max().orElse(0);
        int full = most * (HEIGHT + GAP_Y) - GAP_Y;
        for (int c = 0; c < columns.size(); c++) {
            List<Box> column = columns.get(c);
            int y = MARGIN + top + (full - (column.size() * (HEIGHT + GAP_Y) - GAP_Y)) / 2;
            for (Box b : column) {
                places.put(b.id(), new Place(c, MARGIN + c * (WIDTH + GAP_X), y));
                y += HEIGHT + GAP_Y;
            }
        }
        width = MARGIN + columns.size() * (WIDTH + GAP_X) - GAP_X + LOOP;
        height = 2 * MARGIN + top + Math.max(0, full);
    }

    private void rows(List<Box> alone) {
        if (alone.isEmpty()) {
            return;
        }
        int top = places.isEmpty() ? MARGIN : height + MARGIN;
        titles.append("<text class=\"map-title\" x=\"").append(MARGIN).append("\" y=\"").append(top)
                .append("\">No proven link here</text>");
        int perRow = 3;
        for (int i = 0; i < alone.size(); i++) {
            places.put(alone.get(i).id(), new Place(i % perRow, MARGIN + i % perRow * (WIDTH + GAP_X),
                    top + GAP_Y + i / perRow * (HEIGHT + GAP_Y)));
        }
        width = MARGIN + perRow * (WIDTH + GAP_X) - GAP_X + LOOP;
        height = top + GAP_Y + ((alone.size() - 1) / perRow + 1) * (HEIGHT + GAP_Y) - GAP_Y + MARGIN;
    }

    // ---- drawing ----

    private String draw(String title) {
        StringBuilder rules = new StringBuilder();
        StringBuilder arrows = new StringBuilder();
        StringBuilder links = new StringBuilder();
        for (int i = 0; i < boxes.size(); i++) {
            Box from = boxes.get(i);
            // Hover or keyboard focus on a box shows its own arrows. This needs no script.
            rules.append(".map svg:has(#b").append(i).append(":is(:hover,:focus-visible)) .e").append(i)
                    .append("{stroke:var(--link);stroke-width:2.5;opacity:1;marker-end:url(#arrow-on);}");
            for (int j = 0; j < boxes.size(); j++) {
                if (uses.getOrDefault(from.id(), Map.of()).containsKey(boxes.get(j).id())) {
                    arrows.append("<path class=\"arrow e").append(i).append(" e").append(j).append("\" d=\"")
                            .append(curve(places.get(from.id()), places.get(boxes.get(j).id()))).append("\"/>");
                }
            }
            links.append(box(i, from));
        }
        String head = "\" viewBox=\"0 0 8 8\" refX=\"7\" refY=\"4\" markerWidth=\"8\" markerHeight=\"8\" "
                + "markerUnits=\"userSpaceOnUse\" orient=\"auto\"><path d=\"M0 0L8 4L0 8z\"/></marker>";
        return "<div class=\"map\" role=\"region\" aria-label=\"Map\" tabindex=\"0\"><style>" + rules + "</style>"
                + "<svg role=\"group\" aria-label=\"" + esc(title) + "\" width=\"" + width + "\" height=\"" + height
                + "\" viewBox=\"0 0 " + width + " " + height + "\"><defs><marker id=\"arrow" + head
                + "<marker id=\"arrow-on" + head + "</defs>" + titles + arrows + links + "</svg></div>";
    }

    private String box(int index, Box b) {
        Place p = places.get(b.id());
        return "<a id=\"b" + index + "\" href=\"" + esc(b.href()) + "\"" + (b.id().equals(selected)
                ? " class=\"selected\"" : "") + "><title>" + esc(b.name() + ", " + b.detail()) + "</title><rect x=\"" + p.x()
                + "\" y=\"" + p.y() + "\" width=\"" + WIDTH + "\" height=\"" + HEIGHT + "\" rx=\"4\"/><text x=\""
                + (p.x() + 12) + "\" y=\"" + (p.y() + 20) + "\">" + esc(shorten(b.name(), LONGEST))
                + "</text><text class=\"detail\" x=\"" + (p.x() + 12) + "\" y=\"" + (p.y() + 38) + "\">"
                + esc(shorten(b.detail(), LONGEST + 4)) + "</text></a>";
    }

    /** Keeps the start and the end, because the end of a file name often makes the difference. */
    static String shorten(String text, int longest) {
        int length = text.codePointCount(0, text.length());
        if (length <= longest) {
            return text;
        }
        int start = longest / 3;
        return text.substring(0, text.offsetByCodePoints(0, start)) + "…"
                + text.substring(text.offsetByCodePoints(text.length(), -(longest - start - 1)));
    }

    /** From the side of one box to the near side of the other. The two directions have different heights. */
    private static String curve(Place from, Place to) {
        boolean right = from.column() < to.column();
        boolean same = from.column() == to.column();
        int x1 = right || same ? from.x() + WIDTH : from.x();
        int x2 = right ? to.x() : to.x() + WIDTH;
        int y1 = from.y() + HEIGHT / 2 - 7;
        int y2 = to.y() + HEIGHT / 2 + 7;
        int bend = same ? LOOP : Math.max(GAP_X / 2, Math.abs(x2 - x1) / 2);
        int c1 = right || same ? x1 + bend : x1 - bend;
        int c2 = right ? x2 - bend : x2 + bend;
        return String.format(Locale.ROOT, "M%d %dC%d %d %d %d %d %d", x1, y1, c1, y1, c2, y2, x2, y2);
    }
}
