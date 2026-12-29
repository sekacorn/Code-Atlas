package com.codeatlas.parser.build;

import com.codeatlas.parser.api.ParseRequest;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.file.Path;
import java.time.Duration;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** The time to read a file must not grow much faster than its size, whatever the file contains. */
class BuildReadTimeTest {

    private static final int SIZE = 400_000;

    private static String repeat(String text) {
        return text.repeat(SIZE / text.length());
    }

    static Stream<Arguments> files() {
        return Stream.of(
                Arguments.of("a.gpr", repeat("for Main use (")),
                Arguments.of("a.gpr", repeat("for Source_Dirs use (\"a\")")),
                Arguments.of("a.gpr", repeat("for Main use (\"a\");\n")),
                Arguments.of("build.gradle", "group" + repeat(" ")),
                Arguments.of("build.gradle", "version" + repeat(" ") + "1"),
                Arguments.of("build.gradle", "include" + repeat(" ") + "\u2028b"),
                Arguments.of("build.gradle", "implementation" + repeat(" ")),
                Arguments.of("build.gradle", "api project(" + repeat(" ")),
                Arguments.of("build.gradle", "api project(" + repeat(":") + "'"));
    }

    @ParameterizedTest
    @MethodSource("files")
    void isReadInAShortTime(String file, String text) {
        ParseRequest request = new ParseRequest(file, Path.of(file), text, "hash", "test");
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> new BuildParser().parse(request));
    }
}
