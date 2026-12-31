package com.codeatlas.parser.java;

import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.parser.api.ParseRequest;
import com.codeatlas.parser.api.ParseResult;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JavaLanguageParserTest {

    private final JavaLanguageParser parser = new JavaLanguageParser();

    private ParseResult parse(String content) {
        return parser.parse(new ParseRequest("src/Sample.java",
                Path.of("src/Sample.java"), content, "hash", "java"));
    }

    @Test
    void extractsTypesMethodsFieldsAndContainment() {
        String src = """
                package com.example;

                public class Service {
                    private int count;

                    public int compute(int x) {
                        if (x > 0) {
                            return x + count;
                        }
                        return count;
                    }

                    private void helper() {
                        compute(1);
                    }
                }
                """;
        ParseResult result = parse(src);

        List<Entity> classes = result.entities().stream()
                .filter(e -> e.kind() == EntityKind.CLASS).toList();
        assertEquals(1, classes.size());
        assertEquals("com.example.Service", classes.get(0).qualifiedName());

        Entity compute = result.entities().stream()
                .filter(e -> e.kind() == EntityKind.METHOD && e.name().equals("compute"))
                .findFirst().orElseThrow();
        // base 1 + one if = 2
        assertEquals(2, compute.intAttribute(Entity.Attributes.CYCLOMATIC_COMPLEXITY, -1));
        assertTrue(compute.boolAttribute(Entity.Attributes.EXTERNALLY_EXPOSED, false));

        Entity helper = result.entities().stream()
                .filter(e -> e.kind() == EntityKind.METHOD && e.name().equals("helper"))
                .findFirst().orElseThrow();
        assertEquals("private", helper.attribute(Entity.Attributes.VISIBILITY).orElse(""));

        boolean hasField = result.entities().stream()
                .anyMatch(e -> e.kind() == EntityKind.FIELD && e.name().equals("count"));
        assertTrue(hasField);
    }

    @Test
    void emitsUnresolvedCallEdges() {
        String src = """
                package com.example;
                class A {
                    void run() { doWork(); doWork(); }
                    void doWork() {}
                }
                """;
        ParseResult result = parse(src);
        List<Relationship> calls = result.relationships().stream()
                .filter(r -> r.kind() == RelationshipKind.CALLS).toList();
        assertEquals(2, calls.size());
        assertTrue(calls.stream().noneMatch(Relationship::resolved), "cross-ref resolution is deferred to the Linker");
        assertEquals("doWork", calls.get(0).attributes().get("callName"));
    }

    @Test
    void recordsSyntaxErrorsWithoutThrowing() {
        ParseResult result = parse("class Broken { void x( }");
        assertTrue(result.hasErrors());
    }

    @Test
    void marksNativeMethodsAsAJniBoundary() {
        ParseResult result = parse("""
                class Bridge {
                    native long compute(long h);
                    void ordinary() {}
                }
                """);
        Entity nativeMethod = result.entities().stream()
                .filter(e -> e.kind() == EntityKind.METHOD && e.name().equals("compute"))
                .findFirst().orElseThrow();
        assertTrue(nativeMethod.boolAttribute(Entity.Attributes.NATIVE_METHOD, false),
                "a native method carries the JNI-boundary marker");
        Entity ordinary = result.entities().stream()
                .filter(e -> e.kind() == EntityKind.METHOD && e.name().equals("ordinary"))
                .findFirst().orElseThrow();
        assertTrue(!ordinary.boolAttribute(Entity.Attributes.NATIVE_METHOD, false),
                "a non-native method has no marker");
    }

    private int complexityOf(String source, String method) {
        return parse(source).entities().stream().filter(e -> e.name().equals(method)).findFirst().orElseThrow()
                .intAttribute(Entity.Attributes.CYCLOMATIC_COMPLEXITY, -1);
    }

    /** Each use as "kind from -> name", without the parts of the ids that all have. */
    private List<String> uses(String source, RelationshipKind... kinds) {
        return parse(source).relationships().stream().filter(r -> List.of(kinds).contains(r.kind()))
                .map(r -> r.kind() + " " + r.fromId().replace("java:", "") + " -> " + r.toId()).toList();
    }

    @Test
    void aDefaultOfASwitchIsNoDecision() {
        String cases = "case 1: case 2: return 1; case 3: return 2;";
        assertEquals(4, complexityOf("class A { int f(int i) { switch (i) { " + cases + " } return 0; } }", "f"));
        assertEquals(4, complexityOf("class A { int f(int i) { switch (i) { " + cases + " default: return 0; } } }", "f"));
        assertEquals(3, complexityOf("class A { int f(int i) { return switch (i) { case 1, 2 -> 1; default -> 0; }; } }", "f"));
    }

    @Test
    void aMethodDoesNotHaveTheDecisionsOfAClassInsideIt() {
        String source = """
                class A {
                    Object outer(boolean b) {
                        class Local { int l(int i) { if (i > 0) { return 1; } return 0; } }
                        Object o = new Object() {
                            int x = b ? 1 : 2;
                            public String toString() { return b && x > 1 ? "a" : "b"; }
                        };
                        Runnable r = () -> { if (b) { o.notify(); } };
                        return b ? o : r;
                    }
                }
                """;
        assertEquals(3, complexityOf(source, "outer"), "the last line and the lambda, which is no method of its own");
    }

    @Test
    void aUseInAFieldOrAnInitializerIsNotLost() {
        assertEquals(List.of("CALLS field:A#value -> init", "CALLS field:A#later -> init", "CALLS type:A -> init",
                "CALLS type:A -> init", "CALLS method:A#run() -> init", "INSTANTIATES field:A#none -> None"), uses("""
                class A {
                    static final int value = init();
                    Runnable later = () -> init();
                    Object none = new None();
                    static { init(); }
                    { init(); }
                    void run() { init(); }
                    static int init() { return 5; }
                    static class None { }
                }
                """, RelationshipKind.CALLS, RelationshipKind.INSTANTIATES));
    }

    /** The methods of an anonymous class are not in the model. Its uses belong to the type around it. */
    @Test
    void aUseInAnAnonymousClassIsNotAUseByTheMethodAroundIt() {
        assertEquals(List.of("CALLS type:A -> inside", "CALLS method:A#outer() -> argument", "CALLS type:A -> inside"), uses("""
                class A {
                    Object field = new Object() { void m() { inside(); } };
                    Object outer() {
                        return new Thread(argument()) { public void run() { inside(); } };
                    }
                }
                """, RelationshipKind.CALLS));
    }

    @Test
    void onlyTheMethodThatTheJvmStartsIsAMainMethod() {
        for (String main : List.of("public static void main(String[] a) { }", "public static void main(String... a) { }",
                "static public final void main(final String a[]) { }", "public static void main(java.lang.String[] a) { }")) {
            assertEquals("true", mainFlag("public class A { " + main + " }"), main);
        }
        assertEquals("true", mainFlag("interface A { static void main(String[] a) { } }"));
        for (String other : List.of("private int main(String s) { return 1; }", "private static void main(String[] a) { }",
                "static void main(String[] a) { }", "public void main(String[] a) { }", "public static int main(String[] a) { return 1; }",
                "public static void main(String a) { }", "public static void main(String[][] a) { }",
                "public static void main(String[] a, int b) { }", "public static void main() { }",
                "public static void main(StringBuilder[] a) { }")) {
            assertEquals("", mainFlag("public class A { " + other + " }"), other);
        }
    }

    private String mainFlag(String source) {
        return parse(source).entities().stream().filter(e -> e.name().equals("main")).findFirst().orElseThrow()
                .attribute(Entity.Attributes.MAIN_METHOD).orElse("");
    }
}
