package com.codeatlas.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The dead-code candidates of a small Java program, from the source text to the result. */
class JavaDeadCodeTest {

    /** The parser does not record where a field is read, so it cannot say that nobody reads it. */
    @Test
    void aFieldIsNoCandidateAndAUseInAFieldCounts(@TempDir Path repo) throws IOException {
        Files.writeString(repo.resolve("Sample.java"), """
                package com.x;
                public class Sample {
                    public static final String CRLF = "a";
                    private int count = start();
                    private final Object none = new None();
                    public int next() { return count; }
                    private static int start() { return 5; }
                    private int unused() { return 1; }
                    private static class None { }
                }
                """);
        assertEquals(List.of("com.x.Sample#unused()"), CodeAtlasPipeline.withDiscoveredParsers()
                .run(repo, PipelineConfig.defaults()).analysis().deadCode().stream().map(c -> c.qualifiedName()).toList());
    }
}
