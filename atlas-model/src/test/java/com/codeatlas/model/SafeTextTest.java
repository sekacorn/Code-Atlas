package com.codeatlas.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class SafeTextTest {

    @ParameterizedTest
    @ValueSource(strings = {"", "plain", "\u00fcber \u00e9t\u00e9 \u00df", "\u65e5\u672c\u8a9e", "\u0420\u0443\u0441", "\u05e9\u05dc\u05d5\u05dd",
            "\u0645\u0631\u062d\u0628\u0627", "\u0645\u06cc\u200c\u062e\u0648\u0627\u0647\u0645", "\u0939\u093f\u0928\u094d\u200d\u0926\u0940",
            "\ud83d\ude80 \ud83d\udc69\u200d\ud83d\udcbb \u2764\ufe0f \ud83c\uddef\ud83c\uddf5", "a\u00a0b\u2003c", "\\u001b"})
    void normalTextDoesNotChange(String text) {
        assertSame(text, SafeText.line(text));
        assertSame(text, SafeText.block(text));
    }

    @Test
    void aShortTextHasNoHalfOfAnEmoji() {
        assertEquals("a", SafeText.start("a\ud83d\ude80b", 2));
        assertEquals("a\ud83d\ude80", SafeText.start("a\ud83d\ude80b", 3));
    }

    @Test
    void controlAndDirectionCharactersAreVisible() {
        for (int c = 0; c <= 0xffff; c++) {
            boolean unsafe = c < 0x20 || c >= 0x7f && c <= 0x9f || c == 0x61c || c == 0x200e || c == 0x200f
                    || c >= 0x2028 && c <= 0x202e || c >= 0x2066 && c <= 0x2069 || Character.isSurrogate((char) c);
            String text = "a" + (char) c + "b";
            String expected = switch (c) {
                case '\n' -> "a\\nb";
                case '\r' -> "a\\rb";
                case '\t' -> "a\\tb";
                default -> unsafe ? String.format("a\\u%04xb", c) : text;
            };
            assertEquals(expected, SafeText.line(text));
            assertEquals(c == '\n' || c == '\r' || c == '\t' ? text : expected, SafeText.block(text));
        }
    }
}
