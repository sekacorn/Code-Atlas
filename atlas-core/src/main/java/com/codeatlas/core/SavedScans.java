package com.codeatlas.core;

import com.codeatlas.index.AtlasStore;
import com.codeatlas.index.CachedFileMeta;
import com.codeatlas.parser.api.ParseRequest;
import com.codeatlas.parser.api.RepositoryParser;

import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Knows whether this version of Code Atlas would find the same facts as the version that made a
 * saved scan.
 *
 * <p>Two things decide that. Each file of the index has the id and version of the parser that
 * read it. All other code that has an effect on the facts, such as the linker and the lineage
 * rules, has one version together: {@link #SHARED_VERSION}.
 */
public final class SavedScans {

    /**
     * Raise this when a change outside the parsers can change the saved facts of a scan. The test
     * {@code ParserVersionsTest} fails when that code changes and this number does not.
     */
    public static final String SHARED_VERSION = "3";

    private static final String SHARED = "shared_version";
    private static final String REFERENCES = "references";

    private SavedScans() {
    }

    /** Whether the latest completed scan has the facts that a new scan of the same files would find. */
    public static boolean isCurrent(Path index) {
        ParserRegistry parsers = ParserRegistry.discover();
        try (AtlasStore store = AtlasStore.atPathReadOnly(index)) {
            return hasSharedVersion(store)
                    && store.cacheIndex().values().stream().allMatch(file -> isCurrent(file, parsers));
        }
    }

    private static boolean isCurrent(CachedFileMeta file, ParserRegistry parsers) {
        return CachedFileMeta.UNREADABLE.equals(file.parseStatus()) // no parser read it
                || isFromParser(file, parsers.parserFor(
                        // No Path: another system can have saved a name that this one does not allow.
                        new ParseRequest(file.path(), null, "", file.contentHash(), "unknown")));
    }

    /** Whether the facts of the file come from this version of this parser, or from no parser if it is empty. */
    static boolean isFromParser(CachedFileMeta file, Optional<RepositoryParser> parser) {
        return Objects.equals(file.parserId(), parser.map(RepositoryParser::languageId).orElse(null))
                && Objects.equals(file.parserVersion(), parser.map(RepositoryParser::parserVersion).orElse(null));
    }

    static boolean hasSharedVersion(AtlasStore store) {
        return SHARED_VERSION.equals(store.scanNotes().get(SHARED));
    }

    /** What a scan saves about itself, for {@link AtlasStore#persistCompletedScan}. */
    public static Map<String, String> notes(LinkStats links) {
        return Map.of(SHARED, SHARED_VERSION,
                REFERENCES, links.resolved() + " " + links.unresolved() + " " + links.ambiguous());
    }

    /** The reference counts of the scan. Only a scan that {@link #isCurrent} is sure to have them. */
    static LinkStats references(AtlasStore store) {
        String saved = store.scanNotes().get(REFERENCES);
        if (saved == null) {
            throw new IllegalStateException("An older version of Code Atlas made this index. "
                    + "Run 'atlas scan' on the repository again");
        }
        String[] counts = saved.split(" ");
        return new LinkStats(Integer.parseInt(counts[0]), Integer.parseInt(counts[1]), Integer.parseInt(counts[2]));
    }
}
