package com.codeatlas.parser.ada;

import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.parser.api.ParseRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Compares the parser with 30 subprograms of two real projects that a person worked out from the
 * source. The projects are not in this repository, so the comparison runs only with
 * {@code -Dada.projects=<folder with gnatcoll-core and zip-ada>}. The list gives their commits.
 */
class AdaAccuracyTest {

    private static final String LIST = "/ada-accuracy/subprograms.tsv";

    @Test
    void theListIsUnchanged() throws IOException, GeneralSecurityException {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(read(LIST).getBytes(StandardCharsets.UTF_8));
        assertEquals(read("/ada-accuracy/subprograms.sha256").split(" ")[0], HexFormat.of().formatHex(hash));
    }

    @Test
    @EnabledIfSystemProperty(named = "ada.projects", matches = ".+")
    void theParserAgreesWithTheList() throws IOException {
        Path projects = Path.of(System.getProperty("ada.projects"));
        List<String> wrong = new ArrayList<>();
        int right = 0;
        for (String line : read(LIST).lines().filter(l -> !l.startsWith("#")).skip(1).toList()) {
            String[] want = line.split("\t");
            String[] got = find(projects.resolve(want[0]).resolve(want[1]), want[1], want[2], want[4]);
            String[] expected = {want[4], want[5], want[6], want[7]};
            if (String.join(" ", expected).equalsIgnoreCase(String.join(" ", got))) {
                right++;
            } else {
                wrong.add(want[1] + " " + want[2] + ": expected " + String.join(" ", expected)
                        + ", found " + String.join(" ", got));
            }
        }
        System.out.println("Ada accuracy: " + right + " of " + (right + wrong.size()));
        assertTrue(wrong.isEmpty(), String.join("\n", wrong));
    }

    /** The start, end, parent and complexity of the subprogram that starts at this line. */
    private static String[] find(Path source, String path, String name, String start) throws IOException {
        // The scan reads files in the same way: a byte that is not UTF-8 is no error.
        String text = new String(Files.readAllBytes(source), StandardCharsets.UTF_8);
        for (Entity e : new AdaLanguageParser().parse(new ParseRequest(path, source, text, "hash", "ada")).entities()) {
            if ((e.kind() == EntityKind.PROCEDURE || e.kind() == EntityKind.FUNCTION)
                    && e.name().equalsIgnoreCase(name)
                    && e.location().orElseThrow().startLine() == Integer.parseInt(start)) {
                return new String[] {start, String.valueOf(e.location().get().endLine()), parent(e.qualifiedName()),
                        e.attribute(Entity.Attributes.CYCLOMATIC_COMPLEXITY).orElse("none")};
            }
        }
        return new String[] {"nothing"};
    }

    /** The name without the parameters of each part, and without the last part. */
    private static String parent(String qualifiedName) {
        StringBuilder names = new StringBuilder();
        int depth = 0;
        for (char c : qualifiedName.toCharArray()) {
            depth += c == '(' ? 1 : 0;
            if (depth == 0) {
                names.append(c);
            }
            depth -= c == ')' ? 1 : 0;
        }
        return names.substring(0, Math.max(0, names.lastIndexOf(".")));
    }

    private static String read(String name) throws IOException {
        try (InputStream in = AdaAccuracyTest.class.getResourceAsStream(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
    }
}
