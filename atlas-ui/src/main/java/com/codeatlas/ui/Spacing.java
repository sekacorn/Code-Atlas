package com.codeatlas.ui;

/**
 * The space between letters, words and lines. {@link #WIDE} makes text easier to read for
 * many people with dyslexia.
 *
 * <p>The choice works like {@link Theme}: a cookie keeps it, the server applies it, and text
 * from the cookie never reaches the page.
 */
enum Spacing {
    STANDARD,
    WIDE;

    /** The spacing named by untrusted text, or {@link #STANDARD} for anything else. */
    static Spacing from(String raw) {
        return raw != null && raw.trim().equalsIgnoreCase("wide") ? WIDE : STANDARD;
    }

    String id() {
        return this == WIDE ? "wide" : "standard";
    }

    String label() {
        return this == WIDE ? "Dyslexia-friendly" : "Standard";
    }

    /** The attribute for the {@code <html>} tag: a fixed text, never text from the request. */
    String htmlAttribute() {
        return this == WIDE ? " data-spacing=\"wide\"" : "";
    }
}
