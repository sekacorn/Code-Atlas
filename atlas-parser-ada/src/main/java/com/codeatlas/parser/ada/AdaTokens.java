package com.codeatlas.parser.ada;

import java.util.Locale;

/**
 * Reads the tokens of one Ada file, one after the other. Comments, spaces and the lines of the
 * GNAT preprocessor ({@code #if}) are left out. It never fails: a character that cannot be the
 * start of a token is a token of its own.
 */
final class AdaTokens {

    enum Kind { WORD, STRING, OTHER, END }

    private final String text;
    private int next;
    private int nextLine = 1;

    private Kind kind = Kind.OTHER;
    private int start;
    private int end;
    private int line = 1;
    private String word = "";
    /** A quote after this token begins an attribute such as {@code X'First}, and no character. */
    private boolean beforeAttribute;

    AdaTokens(String text) {
        this.text = text;
    }

    /** Another reader at the same place, to look ahead. */
    private AdaTokens(AdaTokens other) {
        this.text = other.text;
        this.next = other.next;
        this.nextLine = other.nextLine;
        this.word = other.word;
        this.beforeAttribute = other.beforeAttribute;
    }

    Kind kind() {
        return kind;
    }

    int start() {
        return start;
    }

    int end() {
        return end;
    }

    /** The line of the first character. The first line is 1. */
    int line() {
        return line;
    }

    /**
     * The token in lower case, because Ada has no difference between upper and lower case. The
     * name of an attribute has a quote in front, so {@code T'Mod} is never the word {@code mod}.
     */
    String word() {
        return word;
    }

    boolean is(String expected) {
        return word.equals(expected);
    }

    /** The token as the file has it. */
    String text() {
        return text.substring(start, end);
    }

    /** The word after this one. */
    String peek() {
        AdaTokens ahead = new AdaTokens(this);
        ahead.advance();
        return ahead.word;
    }

    void advance() {
        skipToToken();
        start = next;
        line = nextLine;
        if (next >= text.length()) {
            kind = Kind.END;
            word = "";
            end = next;
            return;
        }
        boolean attribute = word.equals("'") && beforeAttribute;
        char c = text.charAt(next);
        if (Character.isLetter(c)) {
            while (next < text.length() && isWordPart(text.charAt(next))) {
                next++;
            }
            token(Kind.WORD, attribute);
            beforeAttribute = attribute || word.equals("all") || !AdaLanguageParser.KEYWORDS.contains(word);
        } else if (c == '"') {
            readString();
            token(Kind.STRING, false);
            beforeAttribute = true;
        } else if (c == '\'' && !beforeAttribute && next + 2 < text.length() && text.charAt(next + 2) == '\'') {
            next += 3;
            token(Kind.OTHER, false);
            word = "''"; // no character may look like a parenthesis or a semicolon
            beforeAttribute = true;
        } else if (Character.isDigit(c)) {
            readNumber();
            token(Kind.OTHER, false);
            beforeAttribute = false;
        } else {
            next++;
            boolean quote = c == '\'';
            boolean before = beforeAttribute;
            token(Kind.OTHER, false);
            beforeAttribute = quote ? before : c == ')' || c == ']';
        }
    }

    private void token(Kind found, boolean attribute) {
        kind = found;
        end = next;
        word = (attribute ? "'" : "") + text.substring(start, end).toLowerCase(Locale.ROOT);
    }

    private void skipToToken() {
        boolean lineIsEmpty = next == 0;
        while (next < text.length()) {
            char c = text.charAt(next);
            if (c == '\n') {
                nextLine++;
                next++;
                lineIsEmpty = true;
            } else if (c == '-' && text.startsWith("--", next) || c == '#' && lineIsEmpty) {
                int newLine = text.indexOf('\n', next);
                next = newLine < 0 ? text.length() : newLine;
            } else if (Character.isWhitespace(c) || c == '\uFEFF') {
                next++;
            } else {
                return;
            }
        }
    }

    /** A string ends at the end of the line, also without a quote. Two quotes are a quote inside it. */
    private void readString() {
        next++;
        while (next < text.length() && text.charAt(next) != '\n') {
            if (text.charAt(next++) == '"') {
                if (next >= text.length() || text.charAt(next) != '"') {
                    return;
                }
                next++;
            }
        }
    }

    /** {@code 1_000}, {@code 16#FF#} or {@code 1.5}, but only the 1 of {@code 1 .. 5} or {@code 1..5}. */
    private void readNumber() {
        while (next < text.length()) {
            char c = text.charAt(next);
            boolean point = c == '.' && next + 1 < text.length() && Character.isDigit(text.charAt(next + 1));
            if (!isWordPart(c) && c != '#' && !point) {
                return;
            }
            next++;
        }
    }

    private static boolean isWordPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }
}
