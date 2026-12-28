package com.codeatlas.scanner;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Keeps a scan inside the repository. By default no link is followed: no symbolic link, no
 * Windows junction and no mounted folder. When links are followed, a link that leaves the
 * repository is still refused, and each target is read through a link only once, so links
 * that point to each other cannot make the scan endless.
 */
final class Links {

    private static final String LINK_TO = "it is a link to a place ";

    /** A link that was not followed, with its real target in the repository. */
    private record Inside(Path link, Path target) {
    }

    private final Path root;
    private final boolean follow;
    private final Set<Path> followed = new HashSet<>();
    private final Set<Path> folders = new HashSet<>();
    private final List<Inside> inside = new ArrayList<>();
    private final List<SkippedFile> skipped;

    /**
     * @param root    the real path of the repository
     * @param skipped receives each link that leads to something that the scan does not read
     */
    Links(Path root, boolean follow, List<SkippedFile> skipped) {
        this.root = root;
        this.follow = follow;
        this.skipped = skipped;
    }

    /** The scan reads this folder. */
    void entered(Path folder) {
        folders.add(folder);
    }

    /** The scan could not read all of this folder. */
    void failed(Path folder) {
        folders.remove(folder);
    }

    /** Whether the scan may read this file or folder. If not, this class reports the link. */
    boolean mayRead(Path path, BasicFileAttributes attributes) {
        // Java reports a junction as "other". When the walk follows links, the attributes
        // are those of the target, so they do not show the link.
        if (path.equals(root) || !follow && !attributes.isSymbolicLink() && !attributes.isOther()) {
            return true;
        }
        Path real;
        try {
            real = path.toRealPath();
            if (!Files.isSymbolicLink(path) && real.equals(realLocation(path))) {
                return true; // not a link, for example a folder that a cloud service manages
            }
        } catch (IOException e) {
            return skip(path, LINK_TO + "that does not exist or cannot be opened");
        }
        if (!real.startsWith(root)) {
            return skip(path, LINK_TO + "outside the repository");
        }
        if (!follow) {
            inside.add(new Inside(path, real));
            return false;
        }
        return followed.add(real) || skip(path, LINK_TO + "that was already read through another link");
    }

    /**
     * Call this after the scan. Only then is it known what the scan read.
     *
     * @param files the real paths of the files that the scan read
     * @return the links that hide nothing, because the scan read their target at its own place
     */
    List<String> toScannedFiles(Set<Path> files) {
        Set<Path> endless = inside.isEmpty() ? Set.of() : foldersThatLeadIntoALoop();
        List<String> links = new ArrayList<>();
        for (Inside i : inside) {
            if (endless.contains(i.target)) {
                skip(i.link, "it is a link that leads into a loop");
            } else if (folders.contains(i.target) || files.contains(i.target)) {
                links.add(RepositoryScanner.relative(root, i.link) + " -> "
                        + RepositoryScanner.relative(root, i.target));
            } else {
                skip(i.link, LINK_TO + "that was not scanned");
            }
        }
        links.sort(null);
        return links;
    }

    /**
     * The folders from which subfolders and links lead into a loop. This removes the folders
     * that lead nowhere until none is left. Each folder and link is used once, so many links
     * do not make this slow.
     */
    private Set<Path> foldersThatLeadIntoALoop() {
        Map<Path, List<Path>> cameFrom = new HashMap<>();
        Map<Path, Integer> waysOut = new HashMap<>();
        for (Path folder : folders) {
            addWay(folder.getParent(), folder, cameFrom, waysOut);
        }
        for (Inside i : inside) {
            addWay(i.link.getParent(), i.target, cameFrom, waysOut);
        }
        Set<Path> left = new HashSet<>(folders);
        left.retainAll(waysOut.keySet());
        Deque<Path> leadNowhere = new ArrayDeque<>();
        folders.stream().filter(f -> !left.contains(f)).forEach(leadNowhere::add);
        while (!leadNowhere.isEmpty()) {
            for (Path from : cameFrom.getOrDefault(leadNowhere.remove(), List.of())) {
                if (waysOut.merge(from, -1, Integer::sum) == 0) {
                    left.remove(from);
                    leadNowhere.add(from);
                }
            }
        }
        return left;
    }

    private void addWay(Path from, Path to, Map<Path, List<Path>> cameFrom, Map<Path, Integer> waysOut) {
        if (from != null && folders.contains(from) && folders.contains(to)) {
            cameFrom.computeIfAbsent(to, k -> new ArrayList<>()).add(from);
            waysOut.merge(from, 1, Integer::sum);
        }
    }

    private boolean skip(Path link, String reason) {
        skipped.add(new SkippedFile(RepositoryScanner.relative(root, link), reason));
        return false;
    }

    /** Where the file or folder is if it is not a link itself. */
    private static Path realLocation(Path path) throws IOException {
        Path folder = path.getParent();
        Path name = path.getFileName();
        return folder == null || name == null ? path : folder.toRealPath().resolve(name);
    }
}
