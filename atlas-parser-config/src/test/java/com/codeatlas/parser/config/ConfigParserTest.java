package com.codeatlas.parser.config;

import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.parser.api.ParseRequest;
import com.codeatlas.parser.api.ParseResult;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigParserTest {

    private final ConfigParser parser = new ConfigParser();

    private ParseResult parse(String name, String content) {
        return parser.parse(new ParseRequest(name, Path.of(name), content, "h", "config"));
    }

    private List<Relationship> configures(ParseResult r) {
        return r.relationships().stream()
                .filter(x -> x.kind() == RelationshipKind.CONFIGURES).toList();
    }

    @Test
    void springXmlBeanClassesBecomeReferences() {
        ParseResult r = parse("beans.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <beans>
                    <bean id="svc" class="com.example.CustomerService"/>
                    <bean id="repo" class="com.example.CustomerRepository">
                        <property name="url" value="jdbc:h2:mem:test"/>
                    </bean>
                </beans>
                """);
        List<Relationship> refs = configures(r);
        assertEquals(2, refs.size(), "two bean classes referenced: " + refs);
        assertTrue(refs.stream().anyMatch(x -> x.toId().equals("com.example.CustomerService")));
        assertTrue(refs.stream().allMatch(x -> x.location().isPresent()
                && x.location().get().startLine() > 0), "XML references carry line numbers");
        // The jdbc URL value is not a class name -> not a reference.
        assertTrue(refs.stream().noneMatch(x -> x.toId().contains("jdbc")));

        Entity config = r.entities().stream().filter(e -> e.kind() == EntityKind.CONFIGURATION)
                .findFirst().orElseThrow();
        assertEquals("config:beans.xml", config.id());
    }

    @Test
    void propertiesClassValuesBecomeReferencesAndSecretsAreMasked() {
        ParseResult r = parse("application.properties", """
                app.handler.class=com.example.JobHandler
                logging.level.root=INFO
                spring.datasource.url=jdbc:postgresql://db/app
                spring.datasource.password=s3cr3t
                api.token=abcdef
                """);
        List<Relationship> refs = configures(r);
        assertEquals(1, refs.size(), "only the class-valued property is a reference: " + refs);
        assertEquals("com.example.JobHandler", refs.get(0).toId());
        assertEquals("app.handler.class", refs.get(0).attributes().get("configKey"));

        Entity config = r.entities().stream().filter(e -> e.kind() == EntityKind.CONFIGURATION)
                .findFirst().orElseThrow();
        assertEquals("2", config.attribute("secretKeysMasked").orElse("0"),
                "password and token keys are masked");
        // No secret value is stored anywhere in the result.
        assertFalse(r.toString().contains("s3cr3t"));
        assertTrue(r.relationships().stream().flatMap(x -> x.attributes().values().stream())
                .noneMatch(v -> v.contains("s3cr3t") || v.contains("abcdef")));
    }

    @Test
    void yamlNestedKeysResolveToDottedPaths() {
        ParseResult r = parse("application.yml", """
                app:
                  mapper:
                    impl: com.example.MapperImpl   # a class reference
                  name: my-app
                security:
                  secret-key: topsecret
                """);
        List<Relationship> refs = configures(r);
        assertEquals(1, refs.size());
        assertEquals("com.example.MapperImpl", refs.get(0).toId());
        assertEquals("app.mapper.impl", refs.get(0).attributes().get("configKey"),
                "nested YAML key path is tracked");
    }

    @Test
    void propertyPathsAndMavenCoordinatesAreNotMistakenForClasses() {
        ParseResult r = parse("misc.properties", """
                logging.level.org.springframework=DEBUG
                build.group=org.apache.commons
                feature.enabled=true
                """);
        assertTrue(configures(r).isEmpty(), "no lowercase-tailed dotted value is a class");
    }

    @Test
    void malformedXmlIsReportedNotThrown() {
        ParseResult r = parse("broken.xml", "<beans><bean class=\"com.x.A\"></beans>");
        assertTrue(r.hasErrors(), "the file failed, so the scan is partial");
        assertTrue(r.issues().get(0).message().contains("XML"), r.issues().toString());
        assertTrue(configures(r).isEmpty(), "a file that cannot be read completely proves no wiring");
    }

    @Test
    void xmlRejectsExternalEntities() {
        ParseResult r = parse("beans.xml", """
                <!DOCTYPE beans [<!ENTITY external SYSTEM "file:///does-not-exist">]>
                <beans><bean class="&external;"/></beans>
                """);
        assertTrue(r.issues().stream().anyMatch(i -> i.message().contains("XML")));
        assertTrue(configures(r).isEmpty(), "external entity content must never become a reference");
    }

    @Test
    void buildDescriptorsAreLeftToTheBuildParser() {
        // The pipeline gives each file to exactly one parser, so ownership must not
        // depend on classpath order: build files belong to atlas-parser-build, which
        // extracts modules, dependencies and declared mains from them.
        assertFalse(parser.supports(request("pom.xml")), "pom.xml is a build descriptor");
        assertFalse(parser.supports(request("app/build.gradle")));
        assertFalse(parser.supports(request("settings.gradle.kts")));
        assertFalse(parser.supports(request("ada/mission.gpr")));
        // Ordinary configuration is still claimed.
        assertTrue(parser.supports(request("beans.xml")));
        assertTrue(parser.supports(request("application.properties")));
        assertTrue(parser.supports(request("config/app.yml")));
    }

    private ParseRequest request(String name) {
        return new ParseRequest(name, Path.of(name), "", "h", "config");
    }

    /** Each marker looks like the name of a class, so only the key shows that it is a secret. */
    @Test
    void valuesOfSecretKeysAreNeverStored() {
        for (String xml : List.of(
                "<property name=\"password\" value=\"demo.Marker\"/>",
                "<password>demo.Marker</password>",
                "<password value=\"demo.Marker\"/>",
                "<password><value>demo.Marker</value></password>",
                "<property name=\"db.password\"><value>demo.Marker</value></property>",
                "<property name=\"password\"><list><bean ref=\"demo.Marker\"/></list></property>",
                "<entry key=\"apiKey\"><![CDATA[demo.Marker]]></entry>",
                "<entry key=\"apiKey\" value-ref=\"demo.Marker\"/>",
                "<entry><key>password</key><value>demo.Marker</value></entry>",
                "<init-param><param-value>demo.Marker</param-value><param-name>password</param-name></init-param>",
                "<x p:password=\"demo.Marker\"/>",
                "<password>&demo.Marker;</password>")) {
            ParseResult r = parse("beans.xml", "<beans>" + xml + "<bean class=\"demo.Wired\"/></beans>");
            String all = r.entities() + " " + r.relationships() + " " + r.issues();
            assertFalse(all.contains("Marker"), xml + " -> " + all);
            assertTrue(r.hasErrors() || all.contains("demo.Wired"), "the other wiring stays: " + all);
            assertTrue(r.hasErrors() || r.entities().get(0).intAttribute("secretKeysMasked", 0) == 1, all);
        }
        for (String yaml : List.of("password: |\n  demo: demo.Marker\n", "password:\n  value: demo.Marker\n")) {
            assertFalse(parse("a.yml", yaml).relationships().toString().contains("Marker"), yaml);
        }
        assertFalse(parse("a.properties", "password=a\\\n  b=demo.Marker\n").relationships().toString().contains("Marker"));
    }

    @Test
    void aClassWithASecretWordInItsNameIsStillWired() {
        ParseResult r = parse("web.xml", """
                <web-app>
                  <display-name>Token service</display-name>
                  <servlet>
                    <servlet-name>password</servlet-name>
                    <servlet-class>com.x.PasswordServlet</servlet-class>
                  </servlet>
                  <bean id="passwordEncoder" class="com.x.Encoder"/>
                </web-app>
                """);
        assertEquals(List.of("com.x.PasswordServlet", "com.x.Encoder"),
                configures(r).stream().map(Relationship::toId).toList());
    }

    @Test
    void manySecretElementsInsideEachOtherAreNotSlow() {
        int depth = 60_000;
        for (String[] element : new String[][] {{"<password v=\"a.B\">", "</password>"},
                {"<e v=\"a.B\"><key>password</key>", "</e>"}}) {
            String xml = "<beans>" + element[0].repeat(depth) + element[1].repeat(depth) + "</beans>";
            ParseResult r = assertTimeoutPreemptively(Duration.ofSeconds(5), () -> parse("beans.xml", xml));
            assertFalse(r.hasErrors(), r.issues().toString());
            assertTrue(configures(r).isEmpty());
        }
    }

    /** The same key and value in each format, and the class names that the parser finds. */
    private void assertClasses(List<String> expected, String key, String value) {
        String xml = value.replace("&", "&amp;");
        String[][] files = {
                {"a.xml", "<c><Parameter name=\"" + key + "\" value=\"" + xml + "\"/></c>"},
                {"a.xml", "<c><p><name>" + key + "</name><value>" + xml + "</value></p></c>"},
                {"a.xml", "<c><" + key + ">" + xml + "</" + key + "></c>"},
                {"a.properties", key + "=" + value + "\n"},
                {"a.yml", key + ": " + value + "\n"},
                {"a.yml", "a:\n  " + key + ": \"" + value + "\"\n"}};
        for (String[] file : files) {
            assertEquals(expected, configures(parse(file[0], file[1])).stream().map(Relationship::toId).toList(), file[1]);
        }
    }

    @Test
    void otherNamesOfAPasswordAreSecretToo() {
        for (String key : List.of("passphrase", "keyPassphrase", "pass-phrase", "PASS_PHRASE", "passcode", "pass_code",
                "passkey", "pass", "Pass", "PASS", "db.pass", "db-pass", "DB_PASS", "dbPass", "DBPass", "dbpass", "userpass",
                "keystorepass", "pass2", "db.pw")) {
            assertClasses(List.of(), key, "demo.Marker");
        }
        for (String key : List.of("bypass", "byPass", "by-pass", "compass", "compass.type", "trespass", "overpass", "bypassCode",
                "bypass-code", "passThrough", "pass-through", "passenger", "passive", "passage",
                "first-pass", "multiPass", "encompass")) {
            assertClasses(List.of("demo.Wired"), key, "demo.Wired");
        }
    }

    @Test
    void theUserAndThePasswordInAnAddressAreNoClassNames() {
        for (String address : List.of("jdbc:h://u:demo.Marker@host", "https://demo.Marker@host/x", "https://demo.Marker:x@host",
                "//u:demo.Marker@host", "u:demo.Marker@host", "demo.Marker@host", "https://u:a@demo.Marker@host",
                "https://u:a/demo.Marker?b#c@host", "https://u:a;demo.Marker,@host", "jdbc:oracle:thin:u/demo.Marker@//host:1/x",
                "a://h, b://u:demo.Marker@host", "jdbc:x://host/db?user=demo.Marker&password=demo.Marker",
                "jdbc:x://host;pass=demo.Marker;a=b", "jdbc:x://host/db?a=b&passphrase=x,demo.Marker")) {
            assertClasses(List.of(), "url", address);
        }
        for (String value : List.of("demo.Wired", "demo.Wired,@other", "a://u:demo.Marker@host demo.Wired",
                "demo.Wired a://u:demo.Marker@host", "driver=demo.Wired;url=a://u:demo.Marker@host",
                "a://h?password=demo.Marker&handler=demo.Wired", "http://host/demo.Wired")) {
            assertClasses(List.of("demo.Wired"), "url", value);
        }
        for (String part : List.of("@", "a:", "a.b@", "://", "a", "pass=", "a ", "pass= ")) {
            // This needs far less than a second. The wide limit is for a busy build computer.
            String longValue = part.repeat(1_000_000 / part.length());
            assertTimeoutPreemptively(Duration.ofSeconds(20), () -> parse("a.properties", "url=x:1 " + longValue), part);
        }
    }
}
