package com.codeatlas.ui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Calculates the WCAG contrast of the color pairs that the pages use, in both themes. */
class StyleTest {

    private static final Pattern COLOR = Pattern.compile("--([a-z-]+):(#[0-9a-f]{6});");

    @ParameterizedTest
    @CsvSource({
        "fg,bg", "fg,bar", "fg,side", "fg,surface", "muted,bg", "muted,bar", "muted,side", "muted,surface",
        "link,bg", "link,bar", "link,side", "link,surface", "select-fg,select", "warn-fg,warn"})
    void textHasAContrastOfAtLeast4point5(String text, String background) {
        assertContrast(4.5, text, background);
    }

    @ParameterizedTest
    @CsvSource({
        "edge,bg", "edge,bar", "edge,side", "edge,surface", "link,select", "warn-edge,warn", "warn-edge,bg"})
    void bordersOfControlsHaveAContrastOfAtLeast3(String border, String background) {
        assertContrast(3, border, background);
    }

    /** Text and links use only colors that the tests above check. */
    @Test
    void everyTextColorIsChecked() {
        Matcher m = Pattern.compile("[;{\\s]color:var\\(--([a-z-]+)\\)").matcher(Style.CSS);
        while (m.find()) {
            assertTrue(Set.of("fg", "muted", "link", "select-fg", "warn-fg").contains(m.group(1)), m.group());
        }
    }

    private static void assertContrast(double minimum, String front, String back) {
        assertEquals(colors(Style.LIGHT).keySet(), colors(Style.DARK).keySet());
        for (String theme : new String[] {Style.LIGHT, Style.DARK}) {
            Map<String, String> c = colors(theme);
            double contrast = contrast(c.get(front), c.get(back));
            assertTrue(contrast >= minimum, front + " on " + back + " has " + contrast + " in " + theme);
        }
    }

    private static Map<String, String> colors(String theme) {
        Map<String, String> out = new HashMap<>();
        Matcher m = COLOR.matcher(theme);
        while (m.find()) {
            out.put(m.group(1), m.group(2));
        }
        return out;
    }

    private static double contrast(String a, String b) {
        double x = luminance(a);
        double y = luminance(b);
        return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
    }

    private static double luminance(String hex) {
        double[] weight = {0.2126, 0.7152, 0.0722};
        double sum = 0;
        for (int i = 0; i < 3; i++) {
            double v = Integer.parseInt(hex.substring(1 + 2 * i, 3 + 2 * i), 16) / 255.0;
            sum += weight[i] * (v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4));
        }
        return sum;
    }
}
