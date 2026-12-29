package com.codeatlas.parser.java;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JavaMemoryTest {

    /** The highest values that were measured with JavaParser, in bytes for each repetition. */
    @Test
    void theEstimateIsNotBelowTheMeasuredMemory() {
        Object[][] measured = {{"A a;", 2_097}, {"A<A>a;", 2_856}, {"int a;", 1_638}, {",A a", 1_632},
                {"a->a,", 2_135}, {",A", 864}, {"a=a;", 1_584}, {";", 281}, {"/**/", 376}, {" \n", 304}};
        for (Object[] m : measured) {
            String code = ((String) m[0]).repeat(1_000);
            long needed = 1_000L * (int) m[1];
            assertTrue(JavaMemory.estimate(code) >= needed, (String) m[0]);
            assertTrue(JavaMemory.max(code.length()) >= needed, (String) m[0]);
        }
    }

    @Test
    void textInCommentsAndLiteralsIsNotCountedAsCode() {
        String words = "one two three four five six ".repeat(1_000);
        long limit = words.length() * 5L + 5_000;
        for (String code : new String[] {"/*" + words + "*/", "//" + words, "\"" + words + "\"",
                "\"\"\"\n" + words + "\"\"\"", "\"\\\"" + words + "\""}) {
            assertTrue(JavaMemory.estimate(code) < limit, code.substring(0, 5));
        }
        // The code after a literal counts again.
        assertEquals(JavaMemory.estimate("x x"),
                JavaMemory.estimate("'\"' x x") - JavaMemory.estimate("'\"' "));
    }

    @Test
    @Timeout(10)
    void codeThatIsNotCompleteIsReadOnlyOnce() {
        for (String part : new String[] {"\"", "'\\", "\\\"", "/*", "\"\"\"", "/"}) {
            assertTrue(JavaMemory.estimate(part.repeat(2_000_000)) > 0);
        }
    }
}
