package com.codeatlas.scanner;

/**
 * A file or folder that the scanner found but did not read, and why.
 * Folders on the list of excluded names, such as {@code target}, are not included.
 */
public record SkippedFile(String relativePath, String reason) {
}
