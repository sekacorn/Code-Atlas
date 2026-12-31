package com.codeatlas.core;

import com.codeatlas.index.AtlasStore;
import com.codeatlas.index.CacheEntry;
import com.codeatlas.index.CachedFileMeta;
import com.codeatlas.model.SoftwareModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A saved scan can be read on another computer, with another system and another language. */
class SavedScansTest {

    @TempDir
    Path work;

    /** Linux allows file names that Windows does not, such as "a:b". No system allows this one. */
    @Test
    void aFileNameThatThisSystemDoesNotAllowIsNoProblem() {
        String name = "a\0b.txt";
        try (AtlasStore store = AtlasStore.atPath(work.resolve("atlas"))) {
            store.persistCompletedScan(store.beginScan("scan-a", "/repo", 1), new SoftwareModel(), Map.of(),
                    List.of(new CacheEntry(new CachedFileMeta(name, "hash", null, null, CachedFileMeta.SKIPPED, 1, 0, 0),
                            List.of(), List.of())), Set.of(name), SavedScans.notes(new LinkStats(0, 0, 0)));
        }
        assertTrue(SavedScans.isCurrent(work.resolve("atlas")));
    }

    /** In Turkish, the small letter of "I" is not "i". */
    @Test
    void theLanguageOfTheComputerDoesNotChangeTheFacts() throws IOException {
        Files.writeString(work.resolve("lib.ads"), "package LIB is\n   procedure INIT;\n   type ITEM is private;\nend LIB;\n");
        Files.writeString(work.resolve("main.adb"), "with Lib; use Lib;\nprocedure MAIN is\n   X : Item;\n"
                + "begin\n   Lib.Init;\n   IF True THEN\n      Init;\n   END IF;\nend MAIN;\n");
        Files.writeString(work.resolve("WIRING.XML"), "<beans><bean id=\"a\" class=\"com.x.Item\"/></beans>");
        Files.writeString(work.resolve("Item.java"), "package com.x;\nclass Item { private void INIT() { } }\n");
        Locale before = Locale.getDefault();
        List<String> expected = facts();
        assertFalse(expected.isEmpty());
        try {
            Locale.setDefault(Locale.forLanguageTag("tr"));
            assertEquals(expected, facts());
        } finally {
            Locale.setDefault(before);
        }
    }

    private List<String> facts() {
        PipelineResult result = CodeAtlasPipeline.withDiscoveredParsers().run(work, PipelineConfig.defaults());
        return java.util.stream.Stream.of(
                result.model().entities().stream().map(e -> e.id() + new java.util.TreeMap<>(e.attributes())),
                result.model().relationships().stream().map(r -> r.kind() + " " + r.fromId() + " " + r.toId() + r.status()),
                result.analysis().deadCode().stream().map(Object::toString))
                .flatMap(s -> s).sorted().toList();
    }
}
