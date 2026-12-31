package com.codeatlas.cli;

import com.codeatlas.core.SavedScans;
import com.codeatlas.index.AtlasStore;
import com.codeatlas.index.IndexException;
import com.codeatlas.index.ScanRecord;
import com.codeatlas.model.SafeText;
import com.codeatlas.reporting.OutputFiles;

import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.CodeSource;

/** What the commands that only read an index say when an older version of Code Atlas made it. */
final class OldScans {

    private OldScans() {
    }

    /**
     * The message for the user with the command that scans again, or null when the saved scan is
     * current. An index that cannot be read gives null too: the command itself reports that.
     *
     * @param indexOption the {@code --index} option, or null
     */
    static String message(Path repository, Path indexOption) {
        Path index = indexOption != null ? indexOption : IndexLocations.defaultIndexFor(repository);
        try {
            String root;
            try (AtlasStore store = AtlasStore.atPathReadOnly(index)) {
                var scan = store.latestCompletedScan();
                if (scan.isEmpty()) {
                    return null;
                }
                root = scan.get().root();
            }
            if (SavedScans.isCurrent(index)) {
                return null;
            }
            return "The saved scan was made by an older or different version of Code Atlas, so its results can be"
                    + " wrong or incomplete." + System.lineSeparator()
                    + "Scan again with this command:" + System.lineSeparator()
                    + "  " + scanCommand(repository, indexOption, root);
        } catch (IndexException e) {
            return null;
        }
    }

    /** Prints the message as a warning. The command goes on, and its normal output stays the same. */
    static void warn(Path repository, Path indexOption) {
        String message = message(repository, indexOption);
        if (message != null) {
            System.err.println("Warning: " + message);
        }
    }

    private static String scanCommand(Path repository, Path indexOption, String scannedRoot) {
        String folder = repository.toAbsolutePath().normalize().toString();
        if (indexOption == null) {
            return program() + " scan " + quoted(folder);
        }
        if (repository.equals(Path.of("."))) {
            // Only --index was given, so the current folder can be any folder. An older version
            // could save a relative path. Nobody can say today what it was relative to.
            folder = isAbsolute(scannedRoot) ? scannedRoot : "<folder of the repository>";
        }
        return program() + " scan " + quoted(folder) + " --index " + quoted(indexOption.toAbsolutePath().toString());
    }

    /** The folder of the last completed scan, or null when it is not known or does not exist here. */
    static Path scannedFolder(Path index) {
        try (AtlasStore store = AtlasStore.atPathReadOnly(index)) {
            String root = store.latestCompletedScan().map(ScanRecord::root).orElse(null);
            return isAbsolute(root) && Files.isDirectory(Path.of(root)) ? Path.of(root) : null;
        } catch (IndexException e) {
            return null;
        }
    }

    /** The start of a message when the index has the scan of another repository, or null. */
    static String otherRepository(Path repository, Path index) {
        String root;
        try (AtlasStore store = AtlasStore.atPathReadOnly(index)) {
            root = store.latestCompletedScan().map(ScanRecord::root).orElse(null);
        } catch (IndexException e) {
            return null; // the command itself reports that
        }
        Path requested = repository.toAbsolutePath().normalize();
        if (root == null || root.equals(requested.toString())
                || isAbsolute(root) && OutputFiles.isSameFolder(Path.of(root), requested)) {
            return null;
        }
        if (!isAbsolute(root) && !SavedScans.isCurrent(index)) {
            return null; // an older version could save a relative path, and its scan is not used
        }
        return "The index has the saved scan of another repository: " + SafeText.line(root) + ".";
    }

    private static boolean isAbsolute(String path) {
        try {
            return path != null && Path.of(path).isAbsolute();
        } catch (InvalidPathException e) {
            return false; // the scan is from another system
        }
    }

    /** How this program was started: from its jar, or by a launcher with the name atlas. */
    private static String program() {
        CodeSource source = OldScans.class.getProtectionDomain().getCodeSource();
        try {
            Path path = source == null ? null : Path.of(source.getLocation().toURI());
            return path != null && path.toString().endsWith(".jar") ? "java -jar " + quoted(path.toString()) : "atlas";
        } catch (URISyntaxException | IllegalArgumentException e) {
            return "atlas";
        }
    }

    private static String quoted(String path) {
        return '"' + path + '"';
    }
}
