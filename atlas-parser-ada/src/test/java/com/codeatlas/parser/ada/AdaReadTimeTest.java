package com.codeatlas.parser.ada;

import com.codeatlas.parser.api.ParseRequest;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.file.Path;
import java.time.Duration;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** The time to read a file must not grow much faster than its size, whatever the file contains. */
class AdaReadTimeTest {

    private static final int SIZE = 400_000;

    private static String repeat(String text) {
        return text.repeat(SIZE / text.length());
    }

    static Stream<String> texts() {
        return Stream.of(
                "procedure A" + repeat(" Pre =>") + "\rb",
                "procedure A Post =>" + repeat(" ") + repeat("b") + "\rb",
                "procedure A" + repeat(" is") + "\rb",
                "procedure A is " + repeat("begin if x then "),
                "procedure A is " + "begin ".repeat(20_000) + "end Zzz; ".repeat(20_000),
                "package body P is " + repeat("procedure A; "),
                "package body P is " + repeat("procedure A is begin null; end A;\n"),
                "package body P is\n" + repeat("procedure A (X : T := "),
                "package body P is\n" + repeat("function F return T is (") + "\n",
                "procedure A is begin X := " + repeat("("),
                "procedure A is begin X := " + repeat("\""),
                "procedure A is begin X" + repeat("'"),
                repeat("with A, "),
                repeat("separate ("),
                repeat("end "),
                repeat("type R is record "));
    }

    @ParameterizedTest
    @MethodSource("texts")
    void isReadInAShortTime(String text) {
        ParseRequest request = new ParseRequest("a.adb", Path.of("a.adb"), text, "hash", "test");
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> new AdaLanguageParser().parse(request));
    }
}
