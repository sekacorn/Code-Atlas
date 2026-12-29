package com.codeatlas.parser.sql;

import com.codeatlas.parser.api.ParseRequest;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.file.Path;
import java.time.Duration;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** The time to read a file must not grow much faster than its size, whatever the file contains. */
class SqlReadTimeTest {

    private static final int SIZE = 400_000;

    private static String repeat(String text) {
        return text.repeat(SIZE / text.length());
    }

    static Stream<String> texts() {
        return Stream.of(
                repeat("CREATE TABLE a("),
                repeat("CREATE TABLE a(b) ") + "c",
                repeat("ALTER TABLE a ADD FOREIGN KEY("),
                repeat("ALTER TABLE a ADD FOREIGN KEY(") + ")");
    }

    @ParameterizedTest
    @MethodSource("texts")
    void isReadInAShortTime(String text) {
        ParseRequest request = new ParseRequest("a.sql", Path.of("a.sql"), text, "hash", "test");
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> new SqlParser().parse(request));
    }
}
