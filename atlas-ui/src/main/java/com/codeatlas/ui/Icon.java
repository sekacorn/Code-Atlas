package com.codeatlas.ui;

/**
 * Small line icons, drawn for Code Atlas. An icon always stands next to text that says
 * the same, so assistive technology skips it. The color comes from the text.
 */
enum Icon {
    ATLAS("<rect x=\"3\" y=\"3\" width=\"14\" height=\"14\" rx=\"2\"/><path d=\"M3 8h14M8 8v9M11 12h3\"/>"),
    START("<path d=\"M5 18V2.5M5 3.5h10l-2.5 3.5 2.5 3.5H5\"/>"),
    WARNING("<path d=\"M10 2.5L18.5 17h-17zM10 8v4M10 14.4v.1\"/>"),
    OVERVIEW("<path d=\"M3 3h6v6H3zM11 3h6v6h-6zM3 11h6v6H3zM11 11h6v6h-6z\"/>"),
    EXPLORE("<path d=\"M2 16V5h6l2 2h8v9z\"/>"),
    GRAPH("<circle cx=\"5\" cy=\"5\" r=\"2\"/><circle cx=\"15\" cy=\"7\" r=\"2\"/><circle cx=\"8\" cy=\"15\" r=\"2\"/>"
            + "<path d=\"M7 5.4l6 1.2M5.6 7l1.8 6M13.8 8.6l-4.6 4.8\"/>"),
    MAP("<path d=\"M2 4h5v4H2zM13 2h5v4h-5zM13 13h5v4h-5zM7 6h3M10 4v11M10 4h3M10 15h3\"/>"),
    COMPLEXITY("<path d=\"M10 18v-5M10 13L5 8V3M10 13l5-5V3M3 5l2-2 2 2M13 5l2-2 2 2\"/>"),
    DEAD_CODE("<path d=\"M6 6l-4 4 4 4M14 6l4 4-4 4M4 17L16 3\"/>"),
    UNRESOLVED("<circle cx=\"10\" cy=\"10\" r=\"8\"/><path d=\"M7.7 7.6a2.3 2.3 0 1 1 3.4 2c-.8.4-1.1.9-1.1 1.7M10 14.2v.1\"/>"),
    SEARCH("<circle cx=\"9\" cy=\"9\" r=\"5.5\"/><path d=\"M13.2 13.2L18 18\"/>"),
    MENU("<path d=\"M3 5h14M3 10h14M3 15h14\"/>");

    private final String shape;

    Icon(String shape) {
        this.shape = shape;
    }

    String svg() {
        return "<svg class=\"icon\" viewBox=\"0 0 20 20\" aria-hidden=\"true\" focusable=\"false\">" + shape + "</svg>";
    }
}
