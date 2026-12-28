package com.codeatlas.scanner;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A file or folder that cannot be read must not disappear from the result. */
class UnreadableFileTest {

    /** Takes away the right to read, and returns the action that gives it back. */
    private static AutoCloseable deny(Path path) throws IOException {
        AclFileAttributeView acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
        if (acl == null) {
            var before = Files.getPosixFilePermissions(path);
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("---------"));
            return () -> Files.setPosixFilePermissions(path, before);
        }
        List<AclEntry> before = acl.getAcl();
        List<AclEntry> denied = new ArrayList<>(before);
        denied.add(0, AclEntry.newBuilder().setType(AclEntryType.DENY).setPrincipal(acl.getOwner())
                .setPermissions(AclEntryPermission.READ_DATA).build());
        acl.setAcl(denied);
        return () -> acl.setAcl(before);
    }

    @Test
    void unreadableFilesAndFoldersAreReported(@TempDir Path root) throws Exception {
        Files.writeString(root.resolve("A.java"), "class A { }");
        Path file = Files.writeString(root.resolve("secret.java"), "class S { }");
        Path folder = Files.createDirectory(root.resolve("private"));
        Files.writeString(folder.resolve("B.java"), "class B { }");
        try (AutoCloseable first = deny(file); AutoCloseable second = deny(folder)) {
            Assumptions.assumeFalse(Files.isReadable(file), "this account can read every file");
            ScanResult result = new RepositoryScanner().scan(root, ScanOptions.defaults());
            assertEquals(List.of("A.java"), result.files().stream().map(ScannedFile::relativePath).toList());
            assertEquals(List.of(
                    new SkippedFile("private", "it could not be read (AccessDeniedException)"),
                    new SkippedFile("secret.java", "it could not be read (AccessDeniedException)")),
                    result.skipped());
        }
    }
}
