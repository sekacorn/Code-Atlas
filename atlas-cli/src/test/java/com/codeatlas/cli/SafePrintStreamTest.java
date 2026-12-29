package com.codeatlas.cli;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SafePrintStreamTest {

    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final PrintStream out = new SafePrintStream(new PrintStream(bytes, true, StandardCharsets.UTF_8));

    @Test
    void everyMethodCleansTheText() {
        String bad = "x\u001b[2J\u009b";
        out.print(bad);
        out.print((Object) bad);
        out.print('\u001b');
        out.print(bad.toCharArray());
        out.println(bad);
        out.println((Object) bad);
        out.println('\u001b');
        out.println(bad.toCharArray());
        out.printf("%s %d%n", bad, 1);
        out.printf(java.util.Locale.ROOT, "%s%n", bad);
        out.format("%s", bad);
        out.append(bad).append(bad, 0, 2).append('\u001b');
        new IllegalStateException(bad).printStackTrace(out);
        String text = bytes.toString(StandardCharsets.UTF_8);
        assertFalse(text.contains("\u001b") || text.contains("\u009b"), text);
        assertTrue(text.contains("x\\u001b[2J\\u009b"), text);
    }

    @Test
    void normalTextDoesNotChange() {
        String text = "a\tb \u00fc \u65e5\u672c \u0645\u0631 \ud83d\ude80";
        out.println(text);
        out.printf("%s|%5.1f%n", text, 1.25);
        out.println(1);
        out.println();
        String line = System.lineSeparator();
        assertEquals(text + line + String.format("%s|%5.1f%n", text, 1.25) + "1" + line + line,
                bytes.toString(StandardCharsets.UTF_8));
    }
}
