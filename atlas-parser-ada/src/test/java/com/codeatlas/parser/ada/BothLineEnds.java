package com.codeatlas.parser.ada;

import com.codeatlas.parser.api.ParseRequest;
import com.codeatlas.parser.api.ParseResult;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Reads each Ada fixture with Linux and with Windows line ends. Both must give the same facts. */
final class BothLineEnds {

    private BothLineEnds() {
    }

    static ParseResult parse(String name, String content) {
        ParseResult linux = parseAsWritten(name, content);
        ParseResult windows = parseAsWritten(name, content.replace("\n", "\r\n"));
        assertEquals(facts(linux), facts(windows), name + " with Windows line ends");
        return linux;
    }

    private static ParseResult parseAsWritten(String name, String content) {
        return new AdaLanguageParser().parse(new ParseRequest(name, Path.of(name), content, "hash", "ada"));
    }

    /** Every value, because two entities are already equal when they have the same id. */
    private static String facts(ParseResult result) {
        Stream<List<Object>> entities = result.entities().stream().map(e -> List.of(e.id(), e.kind(), e.name(),
                e.qualifiedName(), e.location(), e.attributes()));
        Stream<List<Object>> relationships = result.relationships().stream().map(r -> List.of(r.fromId(), r.kind(),
                r.toId(), r.status(), r.location(), r.attributes()));
        return String.join("\n", Stream.concat(entities, relationships).map(Object::toString).toList())
                + "\n" + result.issues();
    }
}
