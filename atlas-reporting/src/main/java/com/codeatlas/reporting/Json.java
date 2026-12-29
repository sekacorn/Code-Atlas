package com.codeatlas.reporting;

import com.codeatlas.model.SafeText;

/**
 * A minimal, dependency-free JSON string escaper. The platform avoids third-party
 * JSON libraries so its output stays lean, deterministic and auditable. Public
 * because the agent tool API renders its results with the same escaping. Control characters
 * and characters for the text direction are escaped, so the output is also safe to print.
 */
public final class Json {

    private Json() {
    }

    public static String quote(String s) {
        if (s == null) {
            return "null";
        }
        StringBuilder b = new StringBuilder(s.length() + 2);
        b.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                default -> {
                    if (SafeText.isUnsafe(s, i)) {
                        b.append(SafeText.escape(c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        b.append('"');
        return b.toString();
    }
}
