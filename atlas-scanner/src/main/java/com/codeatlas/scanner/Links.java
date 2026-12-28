package com.codeatlas.scanner;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashSet;
import java.util.Set;

/**
 * Keeps a scan inside the repository. By default no link is followed: no symbolic link, no
 * Windows junction and no mounted folder. When links are followed, a link that leaves the
 * repository is still refused, and each target is read through a link only once, so links
 * that point to each other cannot make the scan endless.
 */
final class Links {

    private final Path root;
    private final boolean follow;
    private final Set<Path> followed = new HashSet<>();

    /** @param root the real path of the repository */
    Links(Path root, boolean follow) {
        this.root = root;
        this.follow = follow;
    }

    /** The reason why the scan must not read this file or folder, or null when it may. */
    String refuse(Path path, BasicFileAttributes attributes) {
        // Java reports a junction as "other". When the walk follows links, the attributes
        // are those of the target, so they do not show the link.
        if (path.equals(root) || !follow && !attributes.isSymbolicLink() && !attributes.isOther()) {
            return null;
        }
        Path real;
        try {
            real = path.toRealPath();
            if (!Files.isSymbolicLink(path) && real.equals(realLocation(path))) {
                return null; // not a link, for example a folder that a cloud service manages
            }
        } catch (IOException e) {
            return "it is a link to a place that does not exist or cannot be opened";
        }
        if (!follow) {
            return "it is a link, and links are not followed";
        }
        if (!real.startsWith(root)) {
            return "it is a link to a place outside the repository";
        }
        return followed.add(real) ? null : "it is a link to a place that was already read through another link";
    }

    /** Where the file or folder is if it is not a link itself. */
    private static Path realLocation(Path path) throws IOException {
        Path folder = path.getParent();
        Path name = path.getFileName();
        return folder == null || name == null ? path : folder.toRealPath().resolve(name);
    }
}
