package com.codeatlas.scanner;

/**
 * A file or folder that the scanner found but did not read, and why.
 * Folders that are excluded by name are in {@link ScanResult#excludedFolders()} instead.
 */
public record SkippedFile(String relativePath, String reason) {
}
