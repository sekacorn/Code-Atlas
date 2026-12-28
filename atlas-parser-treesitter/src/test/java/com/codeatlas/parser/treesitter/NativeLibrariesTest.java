package com.codeatlas.parser.treesitter;

import com.codeatlas.parser.api.ParseRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The native libraries must come from a place that other accounts cannot change. */
class NativeLibrariesTest {

    private static final Map<String, byte[]> LIBRARIES = Map.of("a.dll", new byte[]{1, 2, 3});

    @Test
    void parserLoadsFromThePrivateDirectory() {
        new PythonParser().parse(new ParseRequest("m.py", Path.of("m.py"), "x = 1\n", "h", "python"));
        Path location = Path.of(System.getProperty(NativeLibraries.LOCATION_PROPERTY));
        assertTrue(location.startsWith(Path.of(System.getProperty("user.home"), ".code-atlas", "native")),
                location::toString);
        for (String name : NativeLibraries.libraryNames(System.getProperty("os.name"), System.getProperty("os.arch"))) {
            assertTrue(Files.isRegularFile(location.resolve("lib").resolve(name)), name);
        }
    }

    @Test
    void replacedLibraryIsRestored(@TempDir Path base) throws IOException {
        Path library = NativeLibraries.install(base, LIBRARIES).resolve("lib/a.dll");
        Files.write(library, new byte[]{9});
        NativeLibraries.install(base, LIBRARIES);
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(library));
        try (Stream<Path> files = Files.list(library.getParent())) {
            assertEquals(List.of(library), files.toList(), "no partial files stay behind");
        }
    }

    @Test
    void onlyTheOwnerCanAccessTheDirectory(@TempDir Path base) throws IOException {
        // A directory that already exists with wider access is restricted too.
        Path root = Files.createDirectory(base.resolve("native"));
        Path library = NativeLibraries.install(base, LIBRARIES).resolve("lib/a.dll");
        AclFileAttributeView acl = Files.getFileAttributeView(root, AclFileAttributeView.class);
        if (acl == null) {
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(root)));
            return;
        }
        assertEquals(1, accounts(root), "directory");
        assertEquals(1, accounts(library), "library");
    }

    private static long accounts(Path path) throws IOException {
        return Files.getFileAttributeView(path, AclFileAttributeView.class).getAcl().stream()
                .map(AclEntry::principal).distinct().count();
    }

    @Test
    void namesMatchTheBinding() {
        assertEquals(List.of("x86_64-windows-tree-sitter.dll", "x86_64-windows-tree-sitter-python.dll"),
                NativeLibraries.libraryNames("Windows 11", "amd64"));
        assertEquals(List.of("aarch64-macos-tree-sitter.dylib", "aarch64-macos-tree-sitter-python.dylib"),
                NativeLibraries.libraryNames("Mac OS X", "aarch64"));
        assertEquals(List.of("x86_64-linux-gnu-tree-sitter.so", "x86_64-linux-gnu-tree-sitter-python.so"),
                NativeLibraries.libraryNames("Linux", "amd64"));
        assertEquals(List.of(), NativeLibraries.libraryNames("SunOS", "sparc"));
    }
}
