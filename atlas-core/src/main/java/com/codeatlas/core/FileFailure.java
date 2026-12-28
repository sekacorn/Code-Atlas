package com.codeatlas.core;

/**
 * One file that a parser could not analyze completely, and why.
 *
 * <p>Both texts can contain text from the analyzed repository, which is not trusted.
 * They are made one line, and control and invisible characters are removed.
 */
public record FileFailure(String path, String reason) {

    private static final int MAX_REASON = 300;

    public FileFailure {
        path = clean(path);
        reason = clean(reason);
        if (reason.codePointCount(0, reason.length()) > MAX_REASON) {
            reason = reason.substring(0, reason.offsetByCodePoints(0, MAX_REASON)) + "...";
        }
    }

    private static String clean(String text) {
        return String.valueOf(text).replaceAll("[\\p{C}\\p{Z}]+", " ").trim();
    }
}
