package com.codeatlas.cli;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A report from a saved scan shows the same reference counts as the report of the scan that made it. */
class SavedScanNumbersTest {

    enum Repository {
        /** The call of save has two possible targets, and the call of log has none. */
        JAVA("App.java", """
                class App {
                    void run() { save(1); log(); }
                    void save(int a) { }
                }
                class Other {
                    void save(int a) { }
                }
                """, "1, 1, 0, 50"),
        /** The same in Ada. The call of Many has nine possible targets, which is too many to link. */
        ADA("ops.adb", """
                package body Ops is
                   procedure Save (A : Integer) is
                   begin
                      null;
                   end Save;
                   procedure Save (A : Float) is
                   begin
                      null;
                   end Save;
                   procedure Run is
                   begin
                      Save (1);
                      Log (2);
                      Many (3);
                   end Run;
                """ + many() + "end Ops;\n", "1, 1, 1, 33"),
        /** Only the use clause makes it certain which Many is called: Inner is a part of Outer. */
        ADA_USE("outer.adb", """
                package body Outer is
                   package body Inner is
                      procedure Many (A : Integer) is
                      begin
                         null;
                      end Many;
                   end Inner;
                """ + many() + """
                end Outer;
                with Outer; use Outer;
                procedure Main is
                begin
                   Inner.Many (1);
                end Main;
                """, "2, 0, 0, 100"),
        /** Only the Java class names the table customer. It is not declared in a file. */
        TABLE_FROM_JAVA("Customer.java", """
                import javax.persistence.Entity;
                import javax.persistence.Table;
                @Entity
                @Table(name = "customer")
                class Customer {
                }
                """, "0, 3, 0, 0");

        private final String file;
        private final String code;
        private final String counts;

        Repository(String file, String code, String counts) {
            this.file = file;
            this.code = code;
            this.counts = counts;
        }

        private static String many() {
            StringBuilder code = new StringBuilder();
            for (int i = 1; i <= 9; i++) {
                code.append("   procedure Many (A : T").append(i).append(") is\n   begin\n      null;\n   end Many;\n");
            }
            return code.toString();
        }
    }

    @TempDir
    Path temp;

    @ParameterizedTest
    @EnumSource
    void theCountsAreTheSame(Repository repository) throws IOException {
        Path repo = Files.createDirectories(temp.resolve("repo"));
        Files.writeString(repo.resolve(repository.file), repository.code);
        if (repository == Repository.TABLE_FROM_JAVA) {
            Files.writeString(repo.resolve("orders.sql"),
                    "CREATE TABLE orders (id INT, customer INT REFERENCES customer(id));\n");
        }
        for (String mode : List.of("new", "reused")) {
            CliRun run = CliRun.atlas("onboard", repo, "--index", temp.resolve("index/atlas"),
                    "--output", temp.resolve(mode));
            assertEquals(0, run.exit(), run.output());
            assertEquals(mode.equals("reused"), run.output().contains("Reusing the latest"), run.output());
            assertEquals(repository.counts, counts(Files.readString(temp.resolve(mode + "/onboarding-report.json"))),
                    mode + " scan");
        }
    }

    @ParameterizedTest
    @CsvSource({"1, PARTIAL", "4, POOR"})
    void theFilesAndTheStatusAreTheSame(int brokenFiles, String status) throws IOException {
        Path repo = Files.createDirectories(temp.resolve("repo"));
        Files.writeString(repo.resolve("App.java"), "class App {\n    void run() { }\n}\n");
        Files.writeString(repo.resolve("orders.sql"), "CREATE TABLE orders (id INT);\n");
        Files.writeString(repo.resolve("pom.xml"),
                "<project><groupId>g</groupId><artifactId>a</artifactId><version>1</version></project>\n");
        Files.writeString(repo.resolve("notes.xyz"), "no parser reads this\n");
        Files.write(repo.resolve("Binary.java"), new byte[] {0, 1, 2, 0, 3});
        for (int i = 0; i < brokenFiles; i++) {
            Files.writeString(repo.resolve("Broken" + i + ".java"), "class Broken" + i + " { void ( }\n");
        }
        String expected = "\"status\": \"" + status + "\", \"filesDiscovered\": " + (5 + brokenFiles)
                + ", \"filesAnalyzed\": 3, \"filesReused\": N, \"filesSkipped\": 1, \"filesFailed\": " + brokenFiles
                + ", \"unsupportedFileTypes\": 1";
        for (String mode : List.of("new", "reused")) {
            CliRun run = CliRun.atlas("onboard", repo, "--index", temp.resolve("index/atlas"),
                    "--output", temp.resolve(mode));
            assertEquals(mode.equals("reused"), run.output().contains("Reusing the latest"), run.output());
            String json = Files.readString(temp.resolve(mode + "/onboarding-report.json"));
            var health = Pattern.compile("\"scanHealth\": \\{(.*?), \"referencesResolved").matcher(json);
            assertTrue(health.find(), json);
            assertEquals(expected, health.group(1).replaceAll("\"filesReused\": -?\\d+", "\"filesReused\": N"),
                    mode + " scan");
        }
    }

    /** Resolved, unresolved and ambiguous references, and the link rate in percent. */
    private static String counts(String json) {
        var numbers = Pattern.compile("\"referencesResolved\": (\\d+), \"referencesUnresolved\": (\\d+), "
                + "\"referencesAmbiguous\": (\\d+), \"resolutionRatePercent\": (\\d+)").matcher(json);
        assertTrue(numbers.find(), json);
        return String.join(", ", numbers.group(1), numbers.group(2), numbers.group(3), numbers.group(4));
    }
}
