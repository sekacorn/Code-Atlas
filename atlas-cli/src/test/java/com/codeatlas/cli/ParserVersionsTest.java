package com.codeatlas.cli;

import com.codeatlas.core.ParserRegistry;
import com.codeatlas.core.SavedScans;
import com.codeatlas.parser.api.RepositoryParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Fails when the code of a parser changes and its version does not. Without a new version, a saved
 * scan would keep the facts of the old code. The same is true for {@link SavedScans#SHARED_VERSION}
 * and the code outside the parsers that has an effect on the facts.
 *
 * <p>{@code parser-versions.tsv} has a version and a checksum of the code for each parser. The test
 * cannot know whether a change has an effect on the facts, so every change needs a new version. The
 * only cost is that files are parsed once more. The build with {@code -Ptreesitter} checks Python.
 */
class ParserVersionsTest {

    private static final Path ROOT = Path.of("..");
    private static final String TABLE = "atlas-cli/src/test/resources/parser-versions.tsv";
    private static final Pattern LIBRARY_VERSION = Pattern.compile("<([a-z-]+)\\.version>[^<]*</");
    /** The libraries that decide what a parser finds, and that have their version in the main pom.xml. */
    private static final Map<String, List<String>> LIBRARIES =
            Map.of("java", List.of("javaparser"), "build", List.of("tomlj"), "pyproject", List.of("tomlj"));

    @Test
    void aChangedParserHasANewVersion() throws IOException {
        Map<String, String> actual = new TreeMap<>();
        for (RepositoryParser parser : ParserRegistry.discover().all()) {
            Path module = moduleOf(parser);
            List<String> libraries = new ArrayList<>(libraries(module.resolve("pom.xml"), null));
            libraries.addAll(libraries(ROOT.resolve("pom.xml"), LIBRARIES.getOrDefault(parser.languageId(), List.of())));
            actual.put(parser.languageId(),
                    parser.parserVersion() + "\t" + checksum(libraries, List.of(module.resolve("src/main"))));
        }
        assertTrue(actual.size() >= 6, actual.toString());
        actual.put("shared", SavedScans.SHARED_VERSION + "\t" + checksum(List.of(), Stream.of("atlas-model/src/main",
                "atlas-parser-api/src/main", "atlas-scanner/src/main", "atlas-index/src/main", "atlas-core/src/main",
                "atlas-analysis/src/main/java/com/codeatlas/analysis/lineage").map(ROOT::resolve).toList()));

        Map<String, String> recorded = new HashMap<>();
        for (String line : Files.readAllLines(ROOT.resolve(TABLE))) {
            String[] columns = line.split("\t", 2);
            recorded.put(columns[0], columns[1]);
        }
        List<String> problems = new ArrayList<>();
        actual.forEach((id, now) -> {
            String before = recorded.getOrDefault(id, "none\tnone");
            if (!before.equals(now)) {
                boolean sameVersion = before.split("\t")[0].equals(now.split("\t")[0]);
                problems.add(sameVersion
                        ? "The code of '" + id + "' has changed, but its version is the same. Raise "
                                + (id.equals("shared") ? "SavedScans.SHARED_VERSION" : "parserVersion() of the parser")
                                + ", then run this test again."
                        : "'" + id + "' has a new version. Put this line into " + TABLE + ":\n" + id + "\t" + now);
            }
        });
        assertTrue(problems.isEmpty(), () -> String.join("\n", problems));
    }

    private static Path moduleOf(RepositoryParser parser) throws IOException {
        String source = "src/main/java/" + parser.getClass().getName().replace('.', '/') + ".java";
        try (Stream<Path> modules = Files.list(ROOT)) {
            return modules.filter(m -> Files.exists(m.resolve(source))).findFirst()
                    .orElseThrow(() -> new IllegalStateException("No module has " + source));
        }
    }

    /** The lines with library versions, all of them or only those with these names. */
    private static List<String> libraries(Path pom, List<String> names) throws IOException {
        return LIBRARY_VERSION.matcher(Files.readString(pom)).results()
                .filter(m -> names == null || names.contains(m.group(1))).map(m -> m.group()).toList();
    }

    private static String checksum(List<String> libraries, List<Path> folders) throws IOException {
        Map<String, Path> files = new TreeMap<>();
        for (Path folder : folders) {
            try (Stream<Path> all = Files.walk(folder)) {
                all.filter(Files::isRegularFile)
                        .forEach(f -> files.put(ROOT.relativize(f).toString().replace('\\', '/'), f));
            }
        }
        assertTrue(!files.isEmpty(), folders.toString());
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(libraries.toString().getBytes(StandardCharsets.UTF_8));
            for (var file : files.entrySet()) {
                // Git can change the ends of the lines.
                String text = Files.readString(file.getValue(), StandardCharsets.ISO_8859_1).replace("\r\n", "\n");
                digest.update((file.getKey() + "\n" + text.length() + "\n").getBytes(StandardCharsets.UTF_8));
                digest.update(text.getBytes(StandardCharsets.ISO_8859_1));
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
