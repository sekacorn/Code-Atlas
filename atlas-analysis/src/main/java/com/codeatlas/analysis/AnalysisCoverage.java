package com.codeatlas.analysis;

import java.util.List;

/**
 * An honest account of how much of the repository was actually understood.
 *
 * <p>A scan is rarely 100% complete on a real codebase: some files have no parser,
 * some fail, some references cannot be resolved. Surfacing these numbers &mdash;
 * and labelling a scan {@link #isPartial() partial} when they are non-zero &mdash;
 * is a core requirement: users must never mistake incomplete analysis for complete
 * coverage.
 *
 * @param filesDiscovered      files found by the scanner (after exclusions)
 * @param filesAnalyzed        files a parser understood without fatal errors
 * @param filesSkipped         files with no parser for their type
 * @param filesFailed          files a parser attempted but reported errors on
 * @param filesUnreadable      files that could not be read as text (e.g. binary)
 * @param filesReused          files whose facts were reused from the parse cache
 *                             (unchanged content, same parser version); counted in
 *                             the other buckets by their original outcome
 * @param unsupportedFileTypes distinct file extensions that had no parser
 * @param referencesResolved   cross-references linked to a concrete target
 * @param referencesUnresolved cross-references whose target was not found
 * @param referencesAmbiguous  cross-references with too many candidates to resolve
 * @param filesNotScanned      files and folders that were found but not read, for example
 *                             because of the size limit; not part of filesDiscovered
 * @param notScanned           the first of them, each with its path and the reason
 * @param excludedFolders      folders that were left out because of their name, such as
 *                             {@code target}; they do not make a scan partial
 * @param linksToScannedFiles  links in the repository to files or folders that the scan read at
 *                             their own place; they do not make a scan partial
 */
public record AnalysisCoverage(int filesDiscovered,
                               int filesAnalyzed,
                               int filesSkipped,
                               int filesFailed,
                               int filesUnreadable,
                               int filesReused,
                               int unsupportedFileTypes,
                               int referencesResolved,
                               int referencesUnresolved,
                               int referencesAmbiguous,
                               int filesNotScanned,
                               List<String> notScanned,
                               List<String> excludedFolders,
                               List<String> linksToScannedFiles) {

    public AnalysisCoverage {
        notScanned = List.copyOf(notScanned);
        excludedFolders = List.copyOf(excludedFolders);
        linksToScannedFiles = List.copyOf(linksToScannedFiles);
    }

    /** Coverage of a scan that read every file it found. */
    public AnalysisCoverage(int filesDiscovered, int filesAnalyzed, int filesSkipped, int filesFailed,
                            int filesUnreadable, int filesReused, int unsupportedFileTypes,
                            int referencesResolved, int referencesUnresolved, int referencesAmbiguous) {
        this(filesDiscovered, filesAnalyzed, filesSkipped, filesFailed, filesUnreadable, filesReused,
                unsupportedFileTypes, referencesResolved, referencesUnresolved, referencesAmbiguous,
                0, List.of(), List.of(), List.of());
    }

    public int totalReferences() {
        return referencesResolved + referencesUnresolved + referencesAmbiguous;
    }

    /** Percentage of detected references that were resolved (100 when there are none). */
    public int resolutionRatePercent() {
        int total = totalReferences();
        return total == 0 ? 100 : (int) Math.round(100.0 * referencesResolved / total);
    }

    /** A scan is partial if anything was skipped/failed/unreadable/not scanned or any reference is unresolved. */
    public boolean isPartial() {
        return filesSkipped > 0 || filesFailed > 0 || filesUnreadable > 0 || filesNotScanned > 0
                || referencesUnresolved > 0 || referencesAmbiguous > 0;
    }
}
