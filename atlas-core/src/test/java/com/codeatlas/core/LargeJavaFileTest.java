package com.codeatlas.core;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A large Java file is analyzed when it fits in memory. If not, only that file fails. */
class LargeJavaFileTest {

    @TempDir
    Path repo;

    @BeforeEach
    void normalFiles() throws IOException {
        for (int i = 0; i < 3; i++) {
            Files.writeString(repo.resolve("Normal" + i + ".java"), "class Normal" + i + " { void run() { } }\n");
        }
    }

    /** One MB of code that needs about 400 MB of memory. */
    private void large(String name) throws IOException {
        Files.writeString(repo.resolve(name + ".java"),
                "class " + name + " { int a; void run() {\n" + "a=a;".repeat(260_000) + "\n} }\n");
    }

    @Test
    @Timeout(200)
    void aFileThatDoesNotFitFailsAndNamesAHeapThatIsLargeEnough() throws Exception {
        large("Large");
        String small = ScanInSmallJvm.scan(repo, "-Xmx256m");
        assertTrue(small.contains("analyzed=3 partial=true"), small);
        assertTrue(small.contains("failed: Large.java"), small);
        Matcher option = Pattern.compile("memory.*(-Xmx\\d+g)").matcher(small);
        assertTrue(option.find(), small);

        String enough = ScanInSmallJvm.scan(repo, option.group(1));
        assertTrue(enough.contains("analyzed=4 "), enough);
        assertFalse(enough.contains("failed: "), enough);
    }

    /** Each file fits in this heap, but not two of them at the same time. */
    @Test
    @Timeout(120)
    void largeFilesAreParsedOneAtATime() throws Exception {
        for (int i = 0; i < 5; i++) {
            large("Large" + i);
        }
        String output = ScanInSmallJvm.scan(repo, "-Xmx900m");
        assertTrue(output.contains("analyzed=8 "), output);
        assertFalse(output.contains("failed: "), output);
    }
}
