package com.codeatlas.parser.treesitter;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Puts the native tree-sitter libraries in a directory that only the current user can
 * access, and tells the binding to load them from there.
 *
 * <p>On its own the binding copies them to the shared temporary directory and loads
 * them without a check, so another account with write access there could replace them.
 */
final class NativeLibraries {

    /** Directory the binding searches before it extracts anything itself. */
    static final String LOCATION_PROPERTY = "tree-sitter-lib";

    private static boolean installed;

    private NativeLibraries() {
    }

    /** Must run before the first use of a binding class, which loads its library. */
    static synchronized void ensureInstalled() throws IOException {
        if (installed) {
            return;
        }
        // A location the user chose wins. On an unknown platform the binding reports the problem.
        if (System.getProperty(LOCATION_PROPERTY) == null) {
            List<String> names = libraryNames(System.getProperty("os.name"), System.getProperty("os.arch"));
            if (!names.isEmpty()) {
                System.setProperty(LOCATION_PROPERTY, install(names).toString());
            }
        }
        installed = true;
    }

    /** Library file names as the binding builds them, or an empty list for an unsupported platform. */
    static List<String> libraryNames(String osName, String osArch) {
        String os = osName.toLowerCase(Locale.ROOT);
        String arch = osArch.toLowerCase(Locale.ROOT);
        String cpu = arch.contains("amd64") || arch.contains("x86_64") ? "x86_64"
                : arch.contains("aarch64") ? "aarch64" : null;
        String suffix = os.contains("windows") ? "windows-%s.dll"
                : os.contains("linux") ? "linux-gnu-%s.so"
                : os.contains("mac") ? "macos-%s.dylib" : null;
        if (cpu == null || suffix == null) {
            return List.of();
        }
        return List.of(cpu + "-" + String.format(suffix, "tree-sitter"),
                cpu + "-" + String.format(suffix, "tree-sitter-python"));
    }

    private static Path install(List<String> names) throws IOException {
        Map<String, byte[]> libraries = new TreeMap<>();
        for (String name : names) {
            try (InputStream in = NativeLibraries.class.getClassLoader().getResourceAsStream("lib/" + name)) {
                if (in == null) {
                    throw new IOException("Missing native library " + name);
                }
                libraries.put(name, in.readAllBytes());
            }
        }
        try {
            return install(Path.of(System.getProperty("user.home"), ".code-atlas"), libraries);
        } catch (IOException | InvalidPathException e) {
            // No usable home directory, as in some containers.
            Path temporary = Files.createTempDirectory("code-atlas-");
            restrictToOwner(temporary);
            return install(temporary, libraries);
        }
    }

    /**
     * Writes the libraries below {@code base} and returns the directory for the binding.
     * The directory name depends on the content, so versions do not overwrite each
     * other. A file that is already there is used only if its bytes are the expected ones.
     */
    static Path install(Path base, Map<String, byte[]> libraries) throws IOException {
        Files.createDirectories(base);
        Path root = base.resolve("native");
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectory(root, ownerOnly(root));
        }
        restrictToOwner(root);
        Path directory = root.resolve(digest(libraries));
        // The binding looks for lib/<file name> below the directory it is given.
        Path lib = Files.createDirectories(directory.resolve("lib"));
        for (Map.Entry<String, byte[]> library : libraries.entrySet()) {
            Path target = lib.resolve(library.getKey());
            if (!hasContent(target, library.getValue())) {
                write(lib, target, library.getValue());
            }
        }
        return directory;
    }

    private static void write(Path directory, Path target, byte[] content) throws IOException {
        Path partial = Files.createTempFile(directory, "partial", ".tmp");
        try {
            Files.write(partial, content);
            Files.move(partial, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            // Another scan may have written and loaded the same file in the meantime.
            if (!hasContent(target, content)) {
                throw e;
            }
        } finally {
            Files.deleteIfExists(partial);
        }
    }

    private static boolean hasContent(Path file, byte[] content) throws IOException {
        return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                && Arrays.equals(Files.readAllBytes(file), content);
    }

    private static String digest(Map<String, byte[]> libraries) {
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            libraries.values().forEach(sha256::update);
            return HexFormat.of().formatHex(sha256.digest()).substring(0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static void restrictToOwner(Path directory) throws IOException {
        AclFileAttributeView acl = Files.getFileAttributeView(directory, AclFileAttributeView.class);
        if (acl != null) {
            acl.setAcl(ownerAcl());
        } else {
            Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        }
    }

    /** The same restriction as an attribute, so the directory is never open to others. */
    private static FileAttribute<?> ownerOnly(Path directory) throws IOException {
        if (Files.getFileAttributeView(directory, AclFileAttributeView.class) == null) {
            return PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"));
        }
        List<AclEntry> entries = ownerAcl();
        return new FileAttribute<List<AclEntry>>() {
            @Override
            public String name() {
                return "acl:acl";
            }

            @Override
            public List<AclEntry> value() {
                return entries;
            }
        };
    }

    private static List<AclEntry> ownerAcl() throws IOException {
        String domain = System.getenv("USERDOMAIN");
        String user = System.getProperty("user.name");
        return List.of(AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(FileSystems.getDefault().getUserPrincipalLookupService()
                        .lookupPrincipalByName(domain == null ? user : domain + "\\" + user))
                .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT)
                .build());
    }
}
