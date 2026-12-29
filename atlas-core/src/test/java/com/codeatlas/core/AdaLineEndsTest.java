package com.codeatlas.core;

import com.codeatlas.model.Entity;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TreeMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The Ada repositories of the other tests give the same model with Linux and with Windows line ends. */
class AdaLineEndsTest {

    private interface Writer {
        void write(Path repo) throws IOException;
    }

    enum Fixture {
        LINEAGE(AdaLineageFixtures::writeMissionApp),
        LINEAGE_AFTER_AN_EDIT(repo -> {
            AdaLineageFixtures.writeMissionApp(repo);
            AdaLineageIncrementalTest.editOperations(repo);
        }),
        BUILD_MEMBERSHIP(BuildMembershipTest::writeFixture),
        CHARACTERIZATION(CharacterizationTest::writeFixture),
        MIXED_LANGUAGES(CodeAtlasPipelineTest::writeMixedRepository),
        GENERIC_PROCEDURE(LinkerSymbolTest::writeJavaAndAda),
        STABLE_IDENTIFIERS(StableIdentifierTest::writeAdaFixture),
        ONE_SPECIFICATION(repo -> Files.writeString(repo.resolve("good.ads"), BadFileTest.GOOD_ADA));

        private final Writer writer;

        Fixture(Writer writer) {
            this.writer = writer;
        }
    }

    @ParameterizedTest
    @EnumSource
    void bothLineEndsGiveTheSameModel(Fixture fixture, @TempDir Path repo) throws IOException {
        fixture.writer.write(repo);
        String linux = facts(repo);
        useWindowsLineEnds(repo);
        assertEquals(linux, facts(repo));
    }

    private static void useWindowsLineEnds(Path repo) throws IOException {
        try (Stream<Path> files = Files.walk(repo)) {
            for (Path file : files.filter(f -> f.toString().matches(".*\\.(ads|adb|gpr)")).toList()) {
                Files.writeString(file, Files.readString(file).replace("\n", "\r\n"));
            }
        }
    }

    /** Every value of the model except the hash of the file, which must be different. */
    private static String facts(Path repo) {
        PipelineResult result = CodeAtlasPipeline.withDiscoveredParsers().run(repo, PipelineConfig.defaults());
        Stream<List<Object>> entities = result.model().entities().stream().map(e -> {
            Map<String, String> attributes = new TreeMap<>(e.attributes());
            attributes.remove(Entity.Attributes.FILE_HASH);
            return List.of(e.id(), e.kind(), e.qualifiedName(), e.location(), attributes);
        });
        Stream<List<Object>> relationships = result.model().relationships().stream().map(r ->
                List.of(r.fromId(), r.kind(), r.toId(), r.status(), r.location(), r.attributes()));
        return String.join("\n", Stream.concat(entities, relationships).map(Object::toString).toList())
                + "\n" + result.coverage() + "\n" + result.analysis().deadCode();
    }
}
