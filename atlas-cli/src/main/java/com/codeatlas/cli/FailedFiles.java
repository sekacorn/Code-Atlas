package com.codeatlas.cli;

import com.codeatlas.core.FileFailure;

import java.util.List;

/** Prints the files that failed in a scan, with the reason for each one. */
final class FailedFiles {

    private static final int MAX_SHOWN = 10;

    private FailedFiles() {
    }

    static void print(List<FileFailure> failures) {
        if (failures.isEmpty()) {
            return;
        }
        System.out.println("  Failed files:");
        failures.stream().limit(MAX_SHOWN)
                .forEach(f -> System.out.println("    " + f.path() + ": " + f.reason()));
        if (failures.size() > MAX_SHOWN) {
            System.out.printf("    ... and %,d more%n", failures.size() - MAX_SHOWN);
        }
    }
}
