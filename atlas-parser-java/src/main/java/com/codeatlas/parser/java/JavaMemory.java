package com.codeatlas.parser.java;

/**
 * Estimates the memory that JavaParser needs for a file. JavaParser keeps an object for
 * each token, each whitespace character and each syntax node, so the need depends on how
 * dense the code is.
 *
 * <p>The numbers come from measurements with JavaParser on a 64-bit JVM with about 60
 * kinds of generated code and with real code. Real code needs about 80 bytes for each
 * character, and the densest code about 520. The estimate was never below the measured
 * value. For real code it is about 2.5 times as high.
 */
final class JavaMemory {

    private static final long PER_WORD = 850;
    private static final long PER_SYMBOL = 400;
    private static final long PER_WHITESPACE = 160;
    private static final long PER_CHARACTER = 4;

    /** More than the densest code needs for each byte of the file. */
    private static final long MAX_PER_BYTE = 700;

    private JavaMemory() {
    }

    static long max(long sizeBytes) {
        return sizeBytes * MAX_PER_BYTE;
    }

    /** Reads the text once. Comments and string literals count as one symbol each. */
    static long estimate(String code) {
        long words = 0;
        long symbols = 0;
        long whitespace = 0;
        int length = code.length();
        int i = 0;
        while (i < length) {
            char c = code.charAt(i);
            if (Character.isJavaIdentifierPart(c)) {
                words++;
                while (i < length && Character.isJavaIdentifierPart(code.charAt(i))) {
                    i++;
                }
            } else if (Character.isWhitespace(c)) {
                whitespace++;
                i++;
            } else {
                symbols++;
                i = endOfSymbol(code, i);
            }
        }
        return words * PER_WORD + symbols * PER_SYMBOL + whitespace * PER_WHITESPACE
                + length * PER_CHARACTER;
    }

    private static int endOfSymbol(String code, int start) {
        if (code.startsWith("//", start)) {
            return endOfLine(code, start);
        }
        if (code.startsWith("/*", start)) {
            return after(code, "*/", start + 2);
        }
        if (code.startsWith("\"\"\"", start)) {
            return after(code, "\"\"\"", start + 3);
        }
        char quote = code.charAt(start);
        if (quote != '"' && quote != '\'') {
            return start + 1;
        }
        int i = start + 1;
        while (i < code.length() && code.charAt(i) != quote && !isLineEnd(code.charAt(i))) {
            i += code.charAt(i) == '\\' ? 2 : 1;
        }
        return Math.min(i + 1, code.length());
    }

    private static boolean isLineEnd(char c) {
        return c == '\n' || c == '\r';
    }

    private static int endOfLine(String code, int start) {
        int i = start;
        while (i < code.length() && !isLineEnd(code.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int after(String code, String end, int from) {
        int found = code.indexOf(end, from);
        return found < 0 ? code.length() : found + end.length();
    }
}
