package com.codeatlas.core;

import java.util.List;
import java.util.ArrayList;
import java.sql.Statement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.DriverManager;
import java.sql.Connection;
import java.nio.charset.StandardCharsets;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.model.SoftwareModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end: configuration parsing links config to code so a framework-wired
 * class is no longer reported as dead, and its wiring is resolved and queryable.
 */
class ConfigWiringTest {

    @Test
    void xmlWiredBeanIsNotDeadCode(@TempDir Path repo) throws IOException {
        Files.createDirectories(repo.resolve("src/com/x"));
        // A package-private, uncalled class: pure static analysis would call it dead…
        Files.writeString(repo.resolve("src/com/x/LegacyJob.java"), """
                package com.x;
                class LegacyJob {
                    void run() { }
                }
                """);
        Files.createDirectories(repo.resolve("conf"));
        Files.writeString(repo.resolve("conf/beans.xml"), """
                <beans>
                    <bean id="job" class="com.x.LegacyJob"/>
                </beans>
                """);

        PipelineResult result = CodeAtlasPipeline.withDiscoveredParsers()
                .run(repo, PipelineConfig.defaults());
        SoftwareModel model = result.model();

        // The CONFIGURES edge resolved from the config file to the class, keeping
        // its source location and config-key evidence through resolution.
        com.codeatlas.model.Relationship configures = model.relationships().stream()
                .filter(r -> r.kind() == RelationshipKind.CONFIGURES && r.resolved()
                        && r.fromId().equals("config:conf/beans.xml")
                        && r.toId().equals("java:type:com.x.LegacyJob"))
                .findFirst().orElseThrow(() -> new AssertionError("config must resolve to the wired class"));
        assertTrue(configures.location().isPresent(), "resolved config edge keeps its location");
        assertTrue(configures.attributes().containsKey("configKey"), "resolved config edge keeps its key");

        // …but because config references it, it is not flagged as dead.
        assertFalse(result.analysis().deadCode().stream()
                        .anyMatch(c -> c.qualifiedName().equals("com.x.LegacyJob")),
                "a config-wired class must not be reported as dead code");

        // The config file was analyzed (not skipped) in coverage.
        assertTrue(result.coverage().filesAnalyzed() >= 2, "the XML file is analyzed");
    }

    /** The index is a file on the disk, so a secret must not be in it at all, not only not in the reports. */
    @Test
    void theSavedIndexHasNoSecretOfAConfigurationFile(@TempDir Path repo, @TempDir Path work)
            throws IOException, SQLException {
        Files.writeString(repo.resolve("beans.xml"), """
                <beans>
                  <property name="password" value="demo.SecretMarker42"/>
                  <password>demo.SecretMarker43</password>
                  <passphrase>demo.SecretMarker49</passphrase>
                  <Parameter name="url" value="jdbc:h://u:demo.SecretMarker50@host"/>
                  <bean class="demo.Wired"/>
                </beans>
                """);
        Files.writeString(repo.resolve("broken.xml"), "<beans><password>&demo.SecretMarker44;</password></beans>");
        Files.writeString(repo.resolve("a.properties"), "password=demo.SecretMarker45\napi.key=a\\\n x=demo.SecretMarker46\n"
                + "passphrase=demo.SecretMarker51\nurl=jdbc:h://u:demo.SecretMarker52@host\n");
        Files.writeString(repo.resolve("a.yml"), "password: demo.SecretMarker47\nsecret:\n  x: demo.SecretMarker48\n"
                + "passphrase: demo.SecretMarker53\nurl: jdbc:h://u:demo.SecretMarker54@host\n");
        Path index = work.resolve("atlas");
        PipelineConfig config = PipelineConfig.builder().indexPath(index).build();
        for (int scan = 0; scan < 2; scan++) {
            CodeAtlasPipeline.withDiscoveredParsers().run(repo, config);
            byte[] file = Files.readAllBytes(Path.of(index + ".mv.db"));
            assertTrue(file.length > 0);
            for (var charset : List.of(StandardCharsets.UTF_8, StandardCharsets.UTF_16BE, StandardCharsets.UTF_16LE)) {
                assertFalse(new String(file, StandardCharsets.ISO_8859_1).contains(
                        new String("SecretMarker".getBytes(charset), StandardCharsets.ISO_8859_1)), charset.name());
            }
        }
        try (Connection db = DriverManager.getConnection("jdbc:h2:file:" + index + ";ACCESS_MODE_DATA=r");
             Statement statement = db.createStatement()) {
            List<String> tables = new ArrayList<>();
            try (ResultSet names = statement.executeQuery("SHOW TABLES")) {
                while (names.next()) {
                    tables.add(names.getString(1));
                }
            }
            assertTrue(tables.size() > 5, tables.toString());
            boolean found = false;
            for (String table : tables) {
                try (ResultSet rows = statement.executeQuery("SELECT * FROM " + table)) {
                    while (rows.next()) {
                        for (int i = 1; i <= rows.getMetaData().getColumnCount(); i++) {
                            String value = String.valueOf(rows.getString(i));
                            assertFalse(value.contains("SecretMarker"), table + ": " + value);
                            found |= value.contains("demo.Wired");
                        }
                    }
                }
            }
            assertTrue(found, "the test reads the tables that have the facts");
        }
    }

    @Test
    void aBrokenXmlFileMakesTheScanPartialAndWiresNothing(@TempDir Path repo, @TempDir Path work) throws IOException {
        Files.writeString(repo.resolve("Hidden.java"), "package demo;\nclass Hidden { }\n");
        Files.writeString(repo.resolve("beans.xml"), "<beans><bean class=\"demo.Hidden\"><invalid></beans>");
        PipelineConfig config = PipelineConfig.builder().indexPath(work.resolve("atlas")).build();
        for (int scan = 0; scan < 2; scan++) { // the second scan could use the saved result
            PipelineResult result = CodeAtlasPipeline.withDiscoveredParsers().run(repo, config);
            assertTrue(result.coverage().isPartial());
            assertEquals(1, result.coverage().filesFailed());
            assertTrue(result.model().diagnostics().stream().anyMatch(d -> d.message().contains("beans.xml")
                    && d.message().contains("XML")), result.model().diagnostics().toString());
            assertTrue(result.model().relationships().stream().noneMatch(r -> r.kind() == RelationshipKind.CONFIGURES));
        }
    }
}
