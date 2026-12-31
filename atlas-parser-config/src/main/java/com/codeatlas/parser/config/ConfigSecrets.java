package com.codeatlas.parser.config;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Recognises configuration keys whose values are likely secrets (passwords,
 * tokens, credentials, connection strings) so they are never stored or reported.
 *
 * <p>This enforces the platform's security requirement that connection strings
 * and credentials must not appear in reports: the parser never persists raw
 * configuration values, and this class provides the classification and masking
 * used when a value would otherwise be surfaced.
 */
public final class ConfigSecrets {

    private static final Set<String> SECRET_MARKERS = Set.of(
            "password", "passwd", "pwd", "secret", "token", "apikey", "api-key", "api_key",
            "credential", "credentials", "privatekey", "private-key", "private_key",
            "accesskey", "access-key", "access_key", "authorization", "auth-token");

    /** For example "passphrase" and "pass-code", but not "bypassCode". */
    private static final Pattern PASS_WORD =
            Pattern.compile("(?<!by|com|tres|over|under|sur)pass[-_ ]?(?:phrase|code|key)");

    /** The parts of a key such as {@code db.pass}, and the words of a part such as {@code dbPass}. */
    private static final Pattern PARTS = Pattern.compile("[^A-Za-z0-9_ -]+");
    private static final Pattern WORDS =
            Pattern.compile("[^A-Za-z]+|(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])");

    /** "Pass" after one of these words is no password, for example in "by-pass" and "firstPass". */
    private static final Set<String> HARMLESS_BEFORE_PASS =
            Set.of("by", "com", "first", "second", "one", "two", "single", "multi", "render");

    /** The last word of a key that has no sign between its words, for example "dbpass". */
    private static final Pattern JOINED_PASS = Pattern.compile(
            "(?:my|db|sql|user|login|admin|root|key|store|ssl|ssh|ftp|http|proxy|mail|smtp|ldap)pass");

    /** A name, and in group 2 the sign for "is" if one comes after it. It never reads a name two times. */
    private static final Pattern PARAMETER = Pattern.compile("([A-Za-z0-9_.-]++)([\"']?\\s{0,3}[=:]\\s{0,3})?+");

    private static final Set<String> USER_PARAMETERS = Set.of("user", "username", "uid");

    private ConfigSecrets() {
    }

    /** Whether a configuration key's value should be treated as a secret. */
    public static boolean isSecretKey(String key) {
        if (key == null) {
            return false;
        }
        String k = key.toLowerCase(Locale.ROOT);
        for (String marker : SECRET_MARKERS) {
            if (k.contains(marker)) {
                return true;
            }
        }
        // A value under a "…url"/"…uri"/"…dsn" key may be a connection string.
        return k.endsWith("dsn") || k.endsWith("connectionstring") || k.endsWith("connection-string")
                || PASS_WORD.matcher(k).find() || endsInPass(key);
    }

    /** Whether "pass" or "pw" is the last word of a part of the key. Many harmless words contain it. */
    private static boolean endsInPass(String key) {
        for (String part : PARTS.split(key)) {
            String before = "";
            String last = "";
            for (String word : WORDS.split(part)) {
                if (!word.isEmpty()) {
                    before = last;
                    last = word.toLowerCase(Locale.ROOT);
                }
            }
            if (last.equals("pw") || last.equals("pass") && !HARMLESS_BEFORE_PASS.contains(before)
                    || last.endsWith("pass") && JOINED_PASS.matcher(last).find()) {
                return true;
            }
        }
        return false;
    }

    /** The value without the user and the password of each address in it. */
    static String withoutLogins(String value) {
        return withoutSecretParameters(value.indexOf('@') < 0 ? value : withoutUserParts(value));
    }

    /**
     * Removes the text before each {@code @}. A password can contain nearly every sign, so the text
     * from the start of the address is removed: from {@code ://}, or from the last space.
     */
    private static String withoutUserParts(String value) {
        StringBuilder out = new StringBuilder(value.length());
        int start = 0; // of the word, or of the address in it
        int name = 0; // of the name before the "@", when the word has no sign of an address
        boolean scheme = false;
        boolean address = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '@') {
                out.setLength(address ? start : name);
            }
            out.append(c);
            if (Character.isWhitespace(c)) {
                start = out.length();
                name = start;
                scheme = false;
                address = false;
            } else if (c == ':' || c == '/') {
                address = true;
                if (!scheme && value.startsWith("://", i)) {
                    scheme = true;
                    start = out.length();
                }
            } else if (c == ',' || c == ';' || c == '=' || c == '(' || c == '[' || c == '{') {
                name = out.length();
            }
        }
        return out.toString();
    }

    /** Removes values such as the one in {@code ?user=me&password=x}. */
    private static String withoutSecretParameters(String value) {
        if (value.indexOf('=') < 0 && value.indexOf(':') < 0) {
            return value;
        }
        StringBuilder out = new StringBuilder(value.length());
        Matcher m = PARAMETER.matcher(value);
        int kept = 0;
        while (m.find()) {
            String sign = m.group(2);
            if (sign == null || !isSecretKey(m.group(1)) && !(sign.contains("=")
                    && USER_PARAMETERS.contains(m.group(1).toLowerCase(Locale.ROOT)))) {
                continue;
            }
            out.append(value, kept, m.end());
            kept = m.end();
            while (kept < value.length() && "&;".indexOf(value.charAt(kept)) < 0
                    && !Character.isWhitespace(value.charAt(kept))) {
                kept++;
            }
            m.region(kept, value.length());
        }
        return out.append(value, kept, value.length()).toString();
    }

    /** A fixed mask; the real value is never retained. */
    public static String mask(String value) {
        return "****";
    }
}
