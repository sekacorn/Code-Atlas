package com.codeatlas.cli;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

class SecurityWorkflowTest {

    /** CodeQL sees only the modules that this command compiles. */
    @Test
    void codeQlAnalyzesTheOptionalParserToo() throws IOException {
        String workflow = Files.readString(Path.of("..", ".github", "workflows", "security.yml"));
        assertTrue(workflow.contains("run: mvn -B -ntp -Ptreesitter clean compile"), workflow);
    }
}
