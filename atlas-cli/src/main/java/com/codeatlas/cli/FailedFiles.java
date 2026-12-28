package com.codeatlas.cli;

import com.codeatlas.core.PipelineResult;

import java.util.List;

/** Prints the files that failed in a scan or that were not scanned, with the reason for each one. */
final class FailedFiles {

    private static final int MAX_SHOWN = 10;

    private FailedFiles() {
    }

    static void print(PipelineResult result) {
        print("Failed files:", result.failures().size(), result.failures().stream().limit(MAX_SHOWN)
                .map(f -> f.path() + ": " + f.reason()).toList());
        print("Files or folders not scanned:", result.coverage().filesNotScanned(),
                result.coverage().notScanned());
    }

    static void printExcluded(PipelineResult result) {
        List<String> folders = result.coverage().excludedFolders();
        print("Folders excluded by name:", folders.size(), folders.stream().limit(MAX_SHOWN).toList());
    }

    private static void print(String title, int count, List<String> first) {
        if (count == 0) {
            return;
        }
        System.out.println("  " + title);
        first.forEach(f -> System.out.println("    " + f));
        if (count > first.size()) {
            System.out.printf("    ... and %,d more%n", count - first.size());
        }
    }
}
