package com.codeatlas.model;

/**
 * Makes text from a repository safe to print. Control characters can send commands to a
 * terminal, and characters for the text direction can change how a line reads. These
 * characters become a visible escape, such as {@code \}{@code u001b}. All other text stays
 * as it is, also text that is not English and emoji.
 */
public final class SafeText {

    private SafeText() {
    }

    /** For a value that must stay on one line: a line break or a tab becomes an escape too. */
    public static String line(String text) {
        return escape(text, false);
    }

    /** For text with more than one line: line breaks and tabs stay. */
    public static String block(String text) {
        return escape(text, true);
    }

    /** Whether the character at this position must not be printed. */
    public static boolean isUnsafe(String text, int index) {
        char c = text.charAt(index);
        if (Character.isSurrogate(c)) {
            // Half of a pair is no character, and a file in UTF-8 cannot contain it.
            return Character.isHighSurrogate(c)
                    ? index + 1 == text.length() || !Character.isLowSurrogate(text.charAt(index + 1))
                    : index == 0 || !Character.isHighSurrogate(text.charAt(index - 1));
        }
        return Character.isISOControl(c)
                || c == 0x061c || c == 0x200e || c == 0x200f // marks for the text direction
                || c >= 0x2028 && c <= 0x202e // separators for lines and paragraphs, and direction
                || c >= 0x2066 && c <= 0x2069; // direction
    }

    /** The first characters of a text, without half of an emoji at the end. */
    public static String start(String text, int length) {
        int end = Character.isHighSurrogate(text.charAt(length - 1)) ? length - 1 : length;
        return text.substring(0, end);
    }

    /** The escape of a character as in Java and JSON. */
    public static String escape(char c) {
        return switch (c) {
            case '\n' -> "\\n";
            case '\r' -> "\\r";
            case '\t' -> "\\t";
            default -> String.format("\\u%04x", (int) c);
        };
    }

    private static String escape(String text, boolean keepLines) {
        if (text == null) {
            return null;
        }
        StringBuilder out = null; // only text with such a character needs a copy
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean escape = isUnsafe(text, i) && !(keepLines && (c == '\n' || c == '\r' || c == '\t'));
            if (escape && out == null) {
                out = new StringBuilder(text.length() + 16).append(text, 0, i);
            }
            if (out != null) {
                if (escape) {
                    out.append(escape(c));
                } else {
                    out.append(c);
                }
            }
        }
        return out == null ? text : out.toString();
    }
}
