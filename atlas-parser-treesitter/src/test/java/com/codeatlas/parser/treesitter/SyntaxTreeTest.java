package com.codeatlas.parser.treesitter;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.treesitter.TSNode;
import org.treesitter.TSParser;
import org.treesitter.TSTree;
import org.treesitter.TreeSitterPython;

import java.nio.charset.StandardCharsets;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** The copy must give the same answers as the library. */
class SyntaxTreeTest {

    private static final String[] FIELDS = {"name", "body", "left", "function", "object", "attribute", "alias",
            "module_name", "superclasses"};

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "import a.b as c, d\nfrom .x import (y as z, w)\n\n@app.route('/')\nclass A(B, m.C):\n"
                    + "    def f(self, *a, k: int = 1) -> dict[str, A]:\n        return [n for n in a if n not in k]\n",
            "x = '\u00e9\ud83d\ude00'; y = x.lower()\nif x is not y:\n    pass  # end\n",
            "try:\n    (a, b) = f(1)[2].g\nexcept (E, F) as e:\n    print(e)\nmatch x:\n    case P(q=1) as r: pass\n",
            "def broken(:\n    x = (1,\nclass\n  def y(): return 'open\n"})
    void copyIsTheSameAsTheTreeOfTheLibrary(String source) throws Exception {
        check(source, (node, tree) -> { });
    }

    @Test
    void copyGrowsForManyShortNodes() throws Exception {
        check("a,".repeat(2_000) + "\n" + "-".repeat(500) + "1\n",
                (root, tree) -> assertEquals(tree.after(SyntaxTree.ROOT), count(root)));
    }

    private static void check(String source, BiConsumer<TSNode, SyntaxTree> more) throws Exception {
        NativeLibraries.ensureInstalled();
        try (TSParser parser = new TSParser()) {
            parser.setLanguage(new TreeSitterPython());
            try (TSTree parsed = parser.parseString(null, source)) {
                TSNode root = parsed.getRootNode();
                SyntaxTree tree = new SyntaxTree(root, source.getBytes(StandardCharsets.UTF_8));
                assertEquals(tree.after(SyntaxTree.ROOT), compare(root, tree, SyntaxTree.ROOT));
                more.accept(root, tree);
            }
        }
    }

    /** Compares a node and everything in it. The result is the number of the next node. */
    private static int compare(TSNode expected, SyntaxTree tree, int node) {
        assertEquals(expected.getType(), tree.type(node));
        assertEquals(expected.getStartByte(), tree.start(node));
        assertEquals(expected.getEndByte(), tree.end(node));
        assertEquals(expected.getStartPoint().getRow() + 1, tree.startLine(node));
        assertEquals(expected.getEndPoint().getRow() + 1, tree.endLine(node));
        for (String field : FIELDS) {
            TSNode child = expected.getChildByFieldName(field);
            int copy = tree.child(node, field);
            assertEquals(child.isNull(), copy == SyntaxTree.NONE, field);
            if (!child.isNull()) {
                assertEquals(child.getStartByte(), tree.start(copy), field);
                assertEquals(child.getType(), tree.type(copy), field);
            }
        }
        int[] children = new int[expected.getNamedChildCount()];
        int next = node + 1;
        for (int i = 0; i < children.length; i++) {
            children[i] = next;
            next = compare(expected.getNamedChild(i), tree, next);
        }
        assertArrayEquals(children, tree.children(node));
        assertEquals(next, tree.after(node));
        return next;
    }

    private static int count(TSNode node) {
        int count = 1;
        for (int i = 0; i < node.getNamedChildCount(); i++) {
            count += count(node.getNamedChild(i));
        }
        return count;
    }
}
