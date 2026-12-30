package com.codeatlas.reporting;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.UUID;

/**
 * Where a result can be written. The repository can come from anybody, so nothing is written into it,
 * and no link that is in it can send a result to another place.
 */
public final class OutputFiles {

    private OutputFiles() {
    }

    /**
     * Whether the path is the repository or a place in it. Links, junctions and other names of a
     * folder do not hide that.
     */
    public static boolean isInside(Path output, Path repository) {
        Path repo = real(repository);
        Path path = output.toAbsolutePath().normalize();
        return isBelow(path, repo) || isBelow(real(path), repo);
    }

    private static boolean isBelow(Path path, Path repo) {
        for (Path p = path; p != null; p = p.getParent()) {
            if (p.equals(repo) || isSameFolder(p, repo)) {
                return true;
            }
        }
        return false;
    }

    /** Whether both paths lead to the same folder. */
    public static boolean isSameFolder(Path a, Path b) {
        try {
            return Files.exists(a) && Files.exists(b) && Files.isSameFile(a, b);
        } catch (IOException e) {
            return false;
        }
    }

    /** The real path of the nearest folder that exists, and the rest of the path after it. */
    private static Path real(Path path) {
        Path absolute = path.toAbsolutePath().normalize();
        for (Path p = absolute; p != null; p = p.getParent()) {
            try {
                return p.toRealPath().resolve(p.relativize(absolute)).normalize();
            } catch (IOException e) {
                // It does not exist, or it cannot be opened. Then its parent is the next one to try.
            }
        }
        return absolute;
    }

    /** Whether the path itself is a symbolic link or a junction. */
    public static boolean isLink(Path path) {
        try {
            BasicFileAttributes a = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return a.isSymbolicLink() || a.isOther(); // Java calls a junction "other"
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Writes a text file. If the name exists already, a new file takes its place. So when the name is
     * a link, the link is replaced and its target stays as it is.
     */
    public static Path write(Path file, String content) throws IOException {
        Path partial = file.resolveSibling("." + file.getFileName() + "." + UUID.randomUUID() + ".tmp");
        try {
            Files.writeString(partial, content, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            try {
                Files.move(partial, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(partial, file, StandardCopyOption.REPLACE_EXISTING);
            }
            return file;
        } finally {
            Files.deleteIfExists(partial);
        }
    }
}
