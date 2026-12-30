package com.codeatlas.parser.treesitter;

import org.treesitter.TSLanguage;
import org.treesitter.TSNode;
import org.treesitter.TSSymbolType;
import org.treesitter.TSTreeCursor;
import org.treesitter.TreeSitterPython;

import java.util.Arrays;

/**
 * A copy of the named nodes of one tree-sitter tree. Each question to a native node is a slow call
 * into the library, and the parser reads the tree many times, so the copy asks each node only once.
 *
 * <p>A node is a number. The numbers follow the source order, a node before its children, so the
 * descendants of a node are the numbers after it, up to {@link #after}. Plain arrays keep the copy
 * small: a file can have millions of nodes.
 */
final class SyntaxTree {

    /** The answer when there is no such node. */
    static final int NONE = -1;
    static final int ROOT = 0;

    private final int[] lineStarts;
    private char[] symbols;
    private byte[] fields;
    private int[] starts;
    private int[] ends;
    private int[] after;
    private int size;

    /** @param utf8 the source text that the tree describes */
    SyntaxTree(TSNode root, byte[] utf8) {
        lineStarts = lineStarts(utf8);
        int expected = utf8.length / 8 + 16;
        symbols = new char[expected];
        fields = new byte[expected];
        starts = new int[expected];
        ends = new int[expected];
        after = new int[expected];
        copy(root);
    }

    /** A cursor moves to the next sibling in constant time. Indexed child access is linear. */
    private void copy(TSNode root) {
        int[] open = new int[64];
        int depth = 0;
        try (TSTreeCursor cursor = new TSTreeCursor(root)) {
            open[0] = add(root, 0);
            while (true) {
                if (cursor.gotoFirstChild()) {
                    if (++depth == open.length) {
                        open = Arrays.copyOf(open, depth * 2);
                    }
                } else {
                    close(open[depth]);
                    while (depth > 0 && !cursor.gotoNextSibling()) {
                        cursor.gotoParent();
                        close(open[--depth]);
                    }
                    if (depth == 0) {
                        return;
                    }
                }
                open[depth] = add(cursor.currentNode(), cursor.currentFieldId());
            }
        }
    }

    /** Keeps a named node. The result is {@link #NONE} for a token such as a comma. */
    private int add(TSNode node, int field) {
        int symbol = node.getSymbol();
        if (!Grammar.isNamed(symbol)) {
            return NONE;
        }
        if (size == starts.length) {
            int more = size + size / 2;
            symbols = Arrays.copyOf(symbols, more);
            fields = Arrays.copyOf(fields, more);
            starts = Arrays.copyOf(starts, more);
            ends = Arrays.copyOf(ends, more);
            after = Arrays.copyOf(after, more);
        }
        symbols[size] = (char) symbol;
        fields[size] = (byte) field;
        starts[size] = node.getStartByte();
        ends[size] = node.getEndByte();
        return size++;
    }

    private void close(int node) {
        if (node != NONE) {
            after[node] = size;
        }
    }

    String type(int node) {
        return Grammar.type(symbols[node]);
    }

    /** First byte of the node in the UTF-8 text. */
    int start(int node) {
        return starts[node];
    }

    /** The byte after the node. */
    int end(int node) {
        return ends[node];
    }

    int length(int node) {
        return ends[node] - starts[node];
    }

    /** The number after the last descendant of the node. */
    int after(int node) {
        return after[node];
    }

    int startLine(int node) {
        return line(starts[node]);
    }

    int endLine(int node) {
        return line(ends[node]);
    }

    /** Whether the node has this role in the node around it, such as the {@code name} of a class. */
    boolean isField(int node, String field) {
        return Grammar.FIELDS[fields[node] & 0xFF].equals(field);
    }

    /** The first child with this role, or {@link #NONE}. */
    int child(int node, String field) {
        for (int child = node + 1; child < after[node]; child = after[child]) {
            if (isField(child, field)) {
                return child;
            }
        }
        return NONE;
    }

    /** The named children in source order. */
    int[] children(int node) {
        int count = 0;
        for (int child = node + 1; child < after[node]; child = after[child]) {
            count++;
        }
        int[] children = new int[count];
        for (int i = 0, child = node + 1; i < count; i++, child = after[child]) {
            children[i] = child;
        }
        return children;
    }

    private int line(int at) {
        int found = Arrays.binarySearch(lineStarts, at);
        return found >= 0 ? found + 1 : -found - 1;
    }

    private static int[] lineStarts(byte[] utf8) {
        int lines = 1;
        for (byte b : utf8) {
            lines += b == '\n' ? 1 : 0;
        }
        int[] starts = new int[lines];
        int line = 1;
        for (int i = 0; i < utf8.length; i++) {
            if (utf8[i] == '\n') {
                starts[line++] = i + 1;
            }
        }
        return starts;
    }

    /** The node types and roles of the Python grammar. They are the same for every file. */
    private static final class Grammar {
        private static final String[] TYPES;
        private static final boolean[] NAMED;
        private static final String[] FIELDS;

        static {
            try (TSLanguage python = new TreeSitterPython()) {
                TYPES = new String[python.symbolCount()];
                NAMED = new boolean[TYPES.length];
                for (int i = 0; i < TYPES.length; i++) {
                    TYPES[i] = python.symbolName(i);
                    NAMED[i] = python.symbolType(i) == TSSymbolType.TSSymbolTypeRegular;
                }
                FIELDS = new String[python.fieldCount() + 1];
                FIELDS[0] = ""; // no role
                for (int i = 1; i < FIELDS.length; i++) {
                    FIELDS[i] = python.fieldNameForId(i);
                }
            }
        }

        /** The library gives a syntax error a number that is not in the grammar. */
        static String type(int symbol) {
            return symbol < TYPES.length ? TYPES[symbol] : "ERROR";
        }

        static boolean isNamed(int symbol) {
            return symbol >= NAMED.length || NAMED[symbol];
        }
    }
}
