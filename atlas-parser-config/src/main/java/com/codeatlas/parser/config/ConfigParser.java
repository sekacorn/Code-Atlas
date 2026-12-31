package com.codeatlas.parser.config;

import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.EvidenceKeys;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.model.ResolutionStatus;
import com.codeatlas.model.SourceLocation;
import com.codeatlas.parser.api.ParseIssue;
import com.codeatlas.parser.api.ParseRequest;
import com.codeatlas.parser.api.ParseResult;
import com.codeatlas.parser.api.RepositoryParser;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.Locator;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.XMLConstants;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Parses configuration files (Spring/JEE XML, {@code .properties}, YAML) into
 * {@code CONFIGURATION} entities and {@code CONFIGURES} references to the code they
 * wire up. Those references let dead-code detection know a framework-invoked class
 * is <em>not</em> dead, and answer "which configuration references this class?".
 *
 * <p>Security: raw configuration values are never stored, likely-secret keys are
 * counted and masked (see {@link ConfigSecrets}), and XML parsing is hardened
 * against XXE (no DTDs, no external entities) — nothing is executed or fetched.
 */
public final class ConfigParser implements RepositoryParser {

    static final String LANGUAGE = "config";
    /** 1.2.0: more names of secret keys, and no names from the user and password of an address. */
    static final String VERSION = "1.2.0";

    @Override
    public String languageId() {
        return LANGUAGE;
    }

    @Override
    public String displayName() {
        return "Configuration (XML / properties / YAML)";
    }

    @Override
    public String parserVersion() {
        return VERSION;
    }

    @Override
    public boolean supports(ParseRequest request) {
        // Build descriptors are owned by the build parser, which extracts modules,
        // dependencies and declared mains from them. The pipeline gives each file to
        // exactly one parser, so this boundary is explicit rather than left to
        // classpath order. (Checked here by name to keep the two parsers independent.)
        if (isBuildFile(request.relativePath())) {
            return false;
        }
        return switch (request.extension()) {
            case "xml", "properties", "yaml", "yml" -> true;
            default -> false;
        };
    }

    /** Mirrors {@code atlas-parser-build}'s ownership; kept local to avoid a module dependency. */
    private static boolean isBuildFile(String relativePath) {
        String name = fileName(relativePath).toLowerCase(Locale.ROOT);
        return name.equals("pom.xml") || name.startsWith("build.gradle")
                || name.startsWith("settings.gradle") || name.endsWith(".gpr");
    }

    @Override
    public ParseResult parse(ParseRequest request) {
        String file = request.relativePath();
        ParseResult.Builder out = ParseResult.builder(LANGUAGE, file);
        String ext = request.extension();

        Entity config = Entity.builder(EntityKind.CONFIGURATION, fileName(file))
                .qualifiedName(file)
                .language(LANGUAGE)
                .location(SourceLocation.ofFile(file))
                .attribute("format", ext)
                .build();

        Emitter emitter = new Emitter(out, config.id(), file);
        try {
            switch (ext) {
                case "properties" -> parseProperties(request.content(), emitter);
                case "yaml", "yml" -> parseYaml(request.content(), emitter);
                case "xml" -> {
                    ParseIssue error = parseXml(request.content(), emitter);
                    if (error != null) {
                        return ParseResult.builder(LANGUAGE, file).issue(error).build();
                    }
                }
                default -> {
                }
            }
        } catch (RuntimeException e) {
            out.issue(ParseIssue.warning("Configuration parse incomplete: " + e.getClass().getSimpleName(), 0));
        }

        // Finalise the config entity with what we found (no raw values retained).
        Entity finalConfig = config.toBuilder()
                .attribute("references", emitter.references)
                .attribute("secretKeysMasked", emitter.secretsMasked)
                .build();
        out.entity(finalConfig);
        out.relationship(Relationship.builder(RelationshipKind.CONTAINS, "file:" + file, finalConfig.id())
                .build());
        return out.build();
    }

    /** Collects CONFIGURES edges and counters while a format handler walks the file. */
    private static final class Emitter {
        private final ParseResult.Builder out;
        private final String configId;
        private final String file;
        private final Set<String> emittedTargets = new LinkedHashSet<>();
        int references;
        int secretsMasked;

        Emitter(ParseResult.Builder out, String configId, String file) {
            this.out = out;
            this.configId = configId;
            this.file = file;
        }

        /** Handles one key/value pair from a config source. */
        void keyValue(String key, String value, int line) {
            if (ConfigSecrets.isSecretKey(key)) {
                secretsMasked++;
                return; // value is a secret: never stored or inspected further
            }
            configureIfClass(key, value, line);
        }

        /** Emits a CONFIGURES reference when {@code value} names a class. */
        void configureIfClass(String key, String value, int line) {
            String className = ClassNames.firstClassName(ConfigSecrets.withoutLogins(value));
            if (className == null) {
                return;
            }
            // De-dupe (config → class) pairs so repeated wiring counts once.
            if (!emittedTargets.add(className + "|" + key)) {
                return;
            }
            references++;
            out.relationship(Relationship.builder(RelationshipKind.CONFIGURES, configId, className)
                    .resolved(false)
                    .status(ResolutionStatus.UNRESOLVED)
                    .location(new SourceLocation(file, Math.max(line, 0), Math.max(line, 0), 0, 0))
                    .attribute(EvidenceKeys.TYPE_NAME, className)
                    .attribute("configKey", key)
                    .attribute(EvidenceKeys.ANALYZER_ID, LANGUAGE + "/" + VERSION)
                    .build());
        }
    }

    // ---- format handlers ----

    private void parseProperties(String content, Emitter emitter) {
        String[] lines = content.split("\n", -1);
        boolean continued = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].strip();
            boolean partOfValue = continued;
            continued = (partOfValue || !line.startsWith("#") && !line.startsWith("!")) && endsInBackslash(line);
            if (partOfValue || line.isEmpty() || line.startsWith("#") || line.startsWith("!")) {
                continue;
            }
            int sep = firstSeparator(line);
            if (sep < 0) {
                continue;
            }
            String key = line.substring(0, sep).strip();
            String value = line.substring(sep + 1).strip();
            emitter.keyValue(key, value, i + 1);
        }
    }

    /**
     * A minimal YAML reader: scalar {@code key: value} pairs, tracking the nesting
     * path for the key. It does not evaluate anchors, block scalars or flow
     * collections — enough to spot class-name values without a YAML dependency.
     */
    private void parseYaml(String content, Emitter emitter) {
        String[] lines = content.split("\n", -1);
        Deque<int[]> indentStack = new ArrayDeque<>();
        Deque<String> keyStack = new ArrayDeque<>();
        for (int i = 0; i < lines.length; i++) {
            String raw = lines[i];
            String line = stripYamlComment(raw).stripTrailing();
            if (line.isBlank() || line.strip().startsWith("-")) {
                continue;
            }
            int indent = indentOf(line);
            String trimmed = line.strip();
            int colon = trimmed.indexOf(':');
            if (colon < 0) {
                continue;
            }
            while (!indentStack.isEmpty() && indentStack.peek()[0] >= indent) {
                indentStack.pop();
                keyStack.pop();
            }
            String key = trimmed.substring(0, colon).strip();
            String value = trimmed.substring(colon + 1).strip();
            String fullKey = keyStack.isEmpty() ? key : String.join(".", reversed(keyStack)) + "." + key;
            // The lines of a block text ("|" or ">") belong to the key, like nested keys.
            if (value.isEmpty() || value.startsWith("|") || value.startsWith(">")) {
                indentStack.push(new int[]{indent});
                keyStack.push(key);
            } else {
                emitter.keyValue(fullKey, unquote(value), i + 1);
            }
        }
    }

    /** @return the reason why the file cannot be read, or null */
    private static ParseIssue parseXml(String content, Emitter emitter) {
        try {
            SAXParserFactory factory = SAXParserFactory.newInstance();
            // XXE hardening: no DTDs, no external entities, no code execution.
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setXIncludeAware(false);
            factory.setNamespaceAware(false);
            SAXParser parser = factory.newSAXParser();
            parser.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            parser.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            XmlHandler handler = new XmlHandler();
            parser.parse(new InputSource(new StringReader(content)), handler);
            handler.emit(emitter);
            return null;
        } catch (SAXParseException e) {
            // Not the message of the exception: it can repeat text of the file.
            return ParseIssue.error(content.contains("<!DOCTYPE")
                    ? "XML with a DOCTYPE is not read, because it can include other files"
                    : "The XML has an error, so nothing in this file is used", Math.max(0, e.getLineNumber()));
        } catch (SAXException | ParserConfigurationException | IOException e) {
            return ParseIssue.error("The XML cannot be read (" + e.getClass().getSimpleName() + ")", 0);
        }
    }

    /** A value of an XML file that can name a class. */
    private static final class XmlValue {
        final String key;
        final String value;
        final int line;
        /** The element that holds it as text, or "". */
        final String element;
        boolean secret;

        XmlValue(String key, String value, int line, String element, boolean secret) {
            this.key = key;
            this.value = value;
            this.line = line;
            this.element = element;
            this.secret = secret;
        }
    }

    /**
     * An element that is open. {@code firstValue} is the number of values that came before it.
     * {@code onlyByKey} is true when only an element in it, such as {@code <key>}, makes it secret.
     */
    private record Open(boolean secret, boolean onlyByKey, int firstValue) {
    }

    /**
     * SAX handler: class-name attribute values and element text become references. Nothing is
     * emitted before the end of the document. Until then, a later element can still show that a
     * value is a secret, and an error can show that the file proves nothing.
     *
     * <p>The key of a value can be the name of an element or of an attribute, an attribute such as
     * {@code name="password"}, or an element next to it such as {@code <key>password</key>}. All
     * values inside an element with a secret key are secrets too.
     */
    private static final class XmlHandler extends DefaultHandler {

        /** An attribute with one of these names contains the key of the element. */
        private static final Set<String> KEY_ATTRIBUTES = Set.of("name", "key", "id", "property", "code");

        private final List<XmlValue> values = new ArrayList<>();
        private final Deque<Open> open = new ArrayDeque<>();
        /** The first and the last value (not included) of each element that a key in it made secret. */
        private final List<int[]> lateSecrets = new ArrayList<>();
        private Locator locator;
        private String currentElement;
        private final StringBuilder text = new StringBuilder();

        @Override
        public void setDocumentLocator(Locator locator) {
            this.locator = locator;
        }

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attributes) {
            boolean inSecret = !open.isEmpty() && open.peek().secret()
                    && !(open.peek().onlyByKey() && isClassElement(qName));
            boolean secret = inSecret || ConfigSecrets.isSecretKey(qName)
                    || hasSecretKey(qName, attributes);
            open.push(new Open(secret, false, values.size()));
            currentElement = qName;
            text.setLength(0);
            for (int i = 0; i < attributes.getLength(); i++) {
                String attr = attributes.getQName(i);
                if (!secret || !KEY_ATTRIBUTES.contains(attr)) {
                    values.add(new XmlValue(qName + "@" + attr, attributes.getValue(i), line(), "",
                            secret || ConfigSecrets.isSecretKey(attr)));
                }
            }
        }

        private static boolean hasSecretKey(String element, Attributes attributes) {
            if (element.equals("bean") || element.endsWith(":bean")) {
                return false; // its id is the name of an object, such as "passwordEncoder"
            }
            for (int i = 0; i < attributes.getLength(); i++) {
                if (KEY_ATTRIBUTES.contains(attributes.getQName(i)) && ConfigSecrets.isSecretKey(attributes.getValue(i))) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            text.append(ch, start, length);
        }

        @Override
        public void endElement(String uri, String localName, String qName) {
            Open ended = open.pop();
            String content = text.toString().strip();
            if (!content.isEmpty() && qName.equals(currentElement)) {
                values.add(new XmlValue(qName, content, line(), qName, ended.secret()));
                if (open.size() > 1 && isKeyElement(qName) && ConfigSecrets.isSecretKey(content)
                        && content.chars().noneMatch(Character::isWhitespace)) {
                    Open parent = open.pop();
                    open.push(new Open(true, parent.onlyByKey() || !parent.secret(), parent.firstValue()));
                }
            }
            text.setLength(0);
            if (ended.onlyByKey()) {
                lateSecrets.add(new int[] {ended.firstValue(), values.size()});
            }
        }

        /** For example {@code servlet-class}, next to a {@code servlet-name}. It is a class and no secret value. */
        private static boolean isClassElement(String name) {
            return name.endsWith("-class");
        }

        private static boolean isKeyElement(String name) {
            String lower = name.toLowerCase(Locale.ROOT);
            return lower.endsWith("name") || lower.endsWith("key");
        }

        void emit(Emitter emitter) {
            int[] change = new int[values.size() + 1];
            for (int[] range : lateSecrets) {
                change[range[0]]++;
                change[range[1]]--;
            }
            int around = 0; // the number of secret elements around the value
            for (int i = 0; i < values.size(); i++) {
                XmlValue v = values.get(i);
                around += change[i];
                v.secret |= around > 0 && !isClassElement(v.element);
                if (!v.secret) {
                    emitter.configureIfClass(v.key, v.value, v.line);
                } else if (!isKeyElement(v.element)) {
                    emitter.secretsMasked++;
                }
            }
        }

        private int line() {
            return locator != null ? locator.getLineNumber() : 0;
        }
    }

    // ---- small helpers ----

    /** The next line continues the value when there is an odd number of backslashes at the end. */
    private static boolean endsInBackslash(String line) {
        int end = line.length();
        while (end > 0 && line.charAt(end - 1) == '\\') {
            end--;
        }
        return (line.length() - end) % 2 != 0;
    }

    private static int firstSeparator(String line) {
        int eq = line.indexOf('=');
        int colon = line.indexOf(':');
        if (eq < 0) {
            return colon;
        }
        if (colon < 0) {
            return eq;
        }
        return Math.min(eq, colon);
    }

    private static String stripYamlComment(String line) {
        boolean inQuote = false;
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inQuote) {
                if (c == quote) {
                    inQuote = false;
                }
            } else if (c == '"' || c == '\'') {
                inQuote = true;
                quote = c;
            } else if (c == '#' && (i == 0 || Character.isWhitespace(line.charAt(i - 1)))) {
                return line.substring(0, i);
            }
        }
        return line;
    }

    private static int indentOf(String line) {
        int i = 0;
        while (i < line.length() && line.charAt(i) == ' ') {
            i++;
        }
        return i;
    }

    private static String unquote(String v) {
        if (v.length() >= 2 && (v.charAt(0) == '"' || v.charAt(0) == '\'')
                && v.charAt(v.length() - 1) == v.charAt(0)) {
            return v.substring(1, v.length() - 1);
        }
        return v;
    }

    private static Iterable<String> reversed(Deque<String> stack) {
        List<String> list = new ArrayList<>(stack);
        java.util.Collections.reverse(list);
        return list;
    }

    private static String fileName(String path) {
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(slash + 1) : path;
    }
}
