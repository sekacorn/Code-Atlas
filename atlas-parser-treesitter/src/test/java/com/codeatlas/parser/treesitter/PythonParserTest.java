package com.codeatlas.parser.treesitter;

import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.model.ResolutionStatus;
import com.codeatlas.parser.api.ParseIssue;
import com.codeatlas.parser.api.ParseRequest;
import com.codeatlas.parser.api.ParseResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Structure extraction from Python source through the native tree-sitter grammar. */
class PythonParserTest {

    private final PythonParser parser = new PythonParser();

    private ParseResult parse(String path, String content) {
        return parser.parse(new ParseRequest(path, Path.of(path), content, "h", "python"));
    }

    private Entity entity(ParseResult r, String id) {
        return r.entities().stream().filter(e -> e.id().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("missing " + id + " in "
                        + r.entities().stream().map(Entity::id).toList()));
    }

    private List<String> targets(ParseResult r, RelationshipKind kind) {
        return r.relationships().stream().filter(x -> x.kind() == kind).map(Relationship::toId).toList();
    }

    @Test
    void claimsOnlyPythonFiles() {
        assertTrue(parser.supports(new ParseRequest("a.py", Path.of("a.py"), "", "h", "python")));
        assertFalse(parser.supports(new ParseRequest("a.rb", Path.of("a.rb"), "", "h", "unknown")));
    }

    @Test
    void extractsClassesMethodsAndFunctionsWithLines() {
        ParseResult r = parse("src/app/service.py", """
                class Service(Base):
                    def run(self):
                        if self.ready and self.ok:
                            self._go()

                async def main():
                    Service().run()
                """);
        Entity type = entity(r, "python:type:src.app.service.Service");
        assertEquals(1, type.location().orElseThrow().startLine());
        Entity run = entity(r, "python:method:src.app.service.Service.run");
        assertEquals(EntityKind.METHOD, run.kind());
        assertEquals(2, run.location().orElseThrow().startLine());
        assertEquals(4, run.location().orElseThrow().endLine());
        assertEquals("3", run.attributes().get(Entity.Attributes.CYCLOMATIC_COMPLEXITY));
        entity(r, "python:function:src.app.service.main");
        assertEquals(List.of("Base"), targets(r, RelationshipKind.INHERITS));
        assertEquals(List.of("_go", "run", "Service"), targets(r, RelationshipKind.CALLS));
        assertTrue(r.issues().isEmpty());
    }

    @Test
    void resolvesEveryImportForm() {
        ParseResult r = parse("app/web/views.py", """
                import os, json as j
                from app.db import Database, Row as R
                from . import forms
                from ..models import User
                from app.util import *
                """);
        assertEquals(List.of("os", "json", "app.db.Database", "app.db.Row", "app.web.forms",
                "app.models.User", "app.util"), targets(r, RelationshipKind.IMPORTS));
    }

    @Test
    void relativeImportInPackageInitStaysInThePackage() {
        assertEquals(List.of("app.core.Engine"),
                targets(parse("app/__init__.py", "from .core import Engine\n"), RelationshipKind.IMPORTS));
        assertEquals(List.of("app.core.Engine"),
                targets(parse("app/web/__init__.py", "from ..core import Engine\n"), RelationshipKind.IMPORTS));
    }

    @Test
    void nonAsciiTextDoesNotShiftNames() {
        ParseResult r = parse("m.py", "x = 'héllo 😀 世界'\ndef après():\n    pass\n");
        assertEquals(2, entity(r, "python:function:m.après").location().orElseThrow().startLine());
    }

    @Test
    void propertySetterDoesNotDuplicateTheEntity() {
        ParseResult r = parse("m.py", """
                class A:
                    @property
                    def x(self): return 1
                    @x.setter
                    def x(self, v): pass
                """);
        assertEquals(1, r.entities().stream().filter(e -> e.name().equals("x")).count());
    }

    @Test
    void privateDecoratedFunctionIsExposedButPlainPrivateIsNot() {
        ParseResult r = parse("m.py", "@app.get('/')\ndef _home(): pass\ndef _helper(): pass\n");
        assertTrue(entity(r, "python:function:m._home").boolAttribute("externallyExposed", false));
        assertFalse(entity(r, "python:function:m._helper").boolAttribute("externallyExposed", true));
    }

    @Test
    void privateCallbackIsReferencedButUnusedPrivateIsNot() {
        ParseResult r = parse("m.py", """
                def _used(): pass
                def _unused(): return _unused
                register(callback=_used)
                """);
        assertEquals(List.of("python:function:m._used"), targets(r, RelationshipKind.REFERENCES));
    }

    @Test
    void syntaxErrorMarksTheFileAsFailedAndGoodCodeSurvives() {
        ParseResult r = parse("m.py", "def good():\n    pass\n\ndef broken(:\n");
        entity(r, "python:function:m.good");
        assertEquals(ParseIssue.Severity.ERROR, r.issues().get(0).severity());
        assertEquals(4, r.issues().get(0).line());
    }

    /** The timeout guards against quadratic tree walks, not only against hangs. */
    @Test
    @Timeout(20)
    void hostileInputNeverThrowsOrStalls() {
        assertFalse(parse("m.py", "").hasErrors());
        assertTrue(parse("m.py", "x = " + "(".repeat(50_000)).hasErrors());
        assertKeepsDeclarations("x = " + "[".repeat(20_000) + "]".repeat(20_000));
        assertKeepsDeclarations("x = [" + "1, ".repeat(100_000) + "]");
        ParseResult invalid = parse("m.py", "bad = '\uD800'\n");
        assertTrue(invalid.hasErrors());
        entity(invalid, "file:m.py");
    }

    /** Recursion would overflow the stack here and lose every declaration in the file. */
    @Test
    @Timeout(20)
    void deepExpressionDoesNotLoseTheFile() {
        assertKeepsDeclarations("x = " + "'a' + ".repeat(20_000) + "'a'");
        ParseResult r = assertKeepsDeclarations("q = q" + ".filter(1)".repeat(20_000));
        assertEquals(20_000, targets(r, RelationshipKind.CALLS).size());
    }

    private ParseResult assertKeepsDeclarations(String statement) {
        ParseResult r = parse("m.py", "def before(): pass\n" + statement + "\nclass After: pass\n");
        assertFalse(r.hasErrors(), () -> r.issues().toString());
        entity(r, "python:function:m.before");
        entity(r, "python:type:m.After");
        return r;
    }

    @Test
    void parallelParsesGiveIdenticalResults() {
        String source = "class A:\n    def f(self): g()\n".repeat(50);
        String expected = describe(parse("m.py", source));
        List<String> results = IntStream.range(0, 400).parallel()
                .mapToObj(i -> describe(parse("m.py", source))).distinct().toList();
        assertEquals(List.of(expected), results);
    }

    private static String describe(ParseResult r) {
        return r.entities().stream().map(e -> e + " " + e.attributes()).toList()
                + r.relationships().stream().map(x -> x + " " + x.location()).toList().toString();
    }

    @Test
    void byteOrderMarkDoesNotShiftNames() {
        ParseResult r = parse("m.py", "\uFEFFimport os\ndef first(): pass\nclass Service:\n    def run(self): first()\n");
        assertEquals(List.of("file:m.py", "python:namespace:m", "python:function:m.first", "python:type:m.Service",
                "python:method:m.Service.run"), r.entities().stream().map(Entity::id).toList());
        assertEquals(List.of("os"), targets(r, RelationshipKind.IMPORTS));
        assertEquals(List.of("first"), targets(r, RelationshipKind.CALLS));
    }

    @Test
    void namesThatPythonCallsItselfArePublic() {
        ParseResult r = parse("m.py", """
                def _generate_next_value_(): pass
                def _a_(): pass
                def __call__(): pass
                def _plain(): pass
                def _half__(): pass
                def __mangled(): pass
                def __mangled_(): pass
                def _(): pass
                """);
        assertEquals(List.of("_generate_next_value_", "_a_", "__call__"), r.entities().stream()
                .filter(e -> e.boolAttribute("externallyExposed", false)).map(Entity::name).toList());
    }

    /** Python ignores a form feed, also in front of code; the grammar alone reports an error. */
    @Test
    void formFeedChangesNeitherStructureNorPositions() {
        String source = """
                \"\"\"Doc\"\"\"
                @
                import os
                @def first():
                    return '@é'
                @class A:
                    def f(self): pass
                @
                    def g(self): first()
                """;
        ParseResult r = parse("m.py", source.replace('@', '\f'));
        assertFalse(r.hasErrors(), () -> r.issues().toString());
        assertEquals(describe(parse("m.py", source.replace("@", ""))), describe(r));
        assertEquals(9, entity(r, "python:method:m.A.g").location().orElseThrow().startLine());
    }

    @Test
    void sourceRootStaysInTheModuleName() {
        assertEquals("app", PythonParser.moduleName("app.py"));
        assertEquals("src.app", PythonParser.moduleName("src/app.py"));
        assertEquals("src.app", PythonParser.moduleName("src/app/__init__.py"));
    }

    @Test
    void containmentFollowsTheSource() {
        ParseResult r = parse("m.py", "class A:\n    def f(self): pass\n");
        assertEquals(List.of("file:m.py>python:namespace:m", "python:namespace:m>python:type:m.A",
                "python:type:m.A>python:method:m.A.f"), r.relationships().stream()
                .filter(x -> x.kind() == RelationshipKind.CONTAINS).map(x -> x.fromId() + ">" + x.toId()).toList());
    }

    @Test
    void functionBodiesContributeImportsAndEveryKindOfDecision() {
        ParseResult r = parse("m.py", """
                def f(x):
                    import json
                    from os import path
                    if x: pass
                    elif not x: pass
                    for i in x: pass
                    while x: pass
                    try: pass
                    except E: pass
                    match x:
                        case 1: pass
                    y = 1 if x and i else 2
                    return [a for a in x if a]
                """);
        assertEquals(List.of("json", "os.path"), targets(r, RelationshipKind.IMPORTS));
        assertEquals("11", entity(r, "python:function:m.f").attributes()
                .get(Entity.Attributes.CYCLOMATIC_COMPLEXITY));
    }

    @Test
    void overloadStubsGiveWayToTheImplementation() {
        ParseResult r = parse("m.py", """
                @overload
                def f(a: int): ...
                @typing.overload
                def f(a: str): ...
                def f(a):
                    if a: return 1
                    if not a: return 2
                """);
        Entity f = entity(r, "python:function:m.f");
        assertEquals("3", f.attributes().get(Entity.Attributes.CYCLOMATIC_COMPLEXITY));
        assertEquals(5, f.location().orElseThrow().startLine());
        assertEquals(1, r.entities().stream().filter(e -> e.name().equals("f")).count());
        entity(parse("m.py", "@overload\ndef g(): ...\n"), "python:function:m.g");
    }

    @Test
    void redefinitionKeepsTheMostComplexOneAndAnyExposure() {
        ParseResult r = parse("m.py", """
                @app.get('/')
                def _h(): pass
                def _h():
                    if x: pass
                """);
        Entity h = entity(r, "python:function:m._h");
        assertEquals("2", h.attributes().get(Entity.Attributes.CYCLOMATIC_COMPLEXITY));
        assertTrue(h.boolAttribute("externallyExposed", false));
    }

    @Test
    void decoratorsWithUnseenUsersExpose() {
        ParseResult r = parse("m.py", """
                @registry.add
                class _Plugin: pass
                class A:
                    @staticmethod
                    def _s(): pass
                    @classmethod
                    def _c(cls): pass
                    @property
                    def _p(self): pass
                    @_p.setter
                    def _p(self, v): pass
                    @property
                    def _r(self): pass
                    def _q(self): pass
                    @_q.setter
                    def _q(self, v): pass
                """);
        assertTrue(entity(r, "python:type:m._Plugin").boolAttribute("externallyExposed", false));
        for (String name : List.of("_s", "_c")) {
            assertFalse(entity(r, "python:method:m.A." + name).boolAttribute("externallyExposed", true), name);
        }
        for (String name : List.of("_p", "_q", "_r")) {
            assertTrue(entity(r, "python:method:m.A." + name).boolAttribute("externallyExposed", false), name);
        }
    }

    @Test
    void unrelatedUsesOfTheSameNameAreNotReferences() {
        ParseResult r = parse("m.py", """
                class A:
                    def _run(self): pass
                class B:
                    def _run(self): pass
                def _total(): pass
                def _key(): pass
                def _param(): pass
                def _field(): pass
                def _item(): pass
                def calc(_param):
                    _total = 0
                    other._field = _total
                    f(_key=_param)
                    return [_item for _item in _total]
                """);
        assertEquals(List.of(), targets(r, RelationshipKind.REFERENCES));
    }

    @Test
    void realUsesOfPrivateNamesAreInferredReferences() {
        ParseResult r = parse("m.py", """
                class _Base: pass
                class A(_Base):
                    def _run(self): pass
                    def _hook(self): pass
                    table = {'h': _hook}
                    def go(self): submit(self._run)
                def _default(): pass
                def _g(): pass
                def f(x=_default):
                    global _g
                    _g = trace(_g)
                """);
        assertEquals(List.of("python:type:m._Base", "python:method:m.A._hook", "python:method:m.A._run",
                "python:function:m._default", "python:function:m._g"), targets(r, RelationshipKind.REFERENCES));
        assertTrue(r.relationships().stream().filter(x -> x.kind() == RelationshipKind.REFERENCES)
                .allMatch(x -> x.status() == ResolutionStatus.INFERRED
                        && "true".equals(x.attributes().get("inferred"))));
    }

    @Test
    void privateAttributeOfAnImportedModuleIsLeftToTheLinker() {
        ParseResult r = parse("app/b.py", """
                import jobs.api as j
                from . import a
                register(a._hook, j.x._cb, self._own)
                a._called()
                """);
        List<Relationship> references = r.relationships().stream()
                .filter(x -> x.kind() == RelationshipKind.REFERENCES).toList();
        assertEquals(List.of("app.a._hook", "jobs.api.x._cb"),
                references.stream().map(Relationship::toId).toList());
        assertTrue(references.stream().noneMatch(Relationship::resolved));
    }

    // ---- full names ----

    /** Each call as "name=full name", in the order of the code. "?" is a name without proof. */
    private List<String> calls(String code) {
        return parse("src/shop/cart.py", code).relationships().stream().filter(x -> x.kind() == RelationshipKind.CALLS)
                .map(x -> x.toId() + "=" + x.attributes().getOrDefault("absoluteName", "?")).toList();
    }

    /** The names without a call, as "form user full name lines". */
    private List<String> names(String code) {
        return parse("src/shop/cart.py", code).relationships().stream()
                .map(x -> x.attributes().getOrDefault("namesInFile", "")).filter(x -> !x.isEmpty())
                .flatMap(String::lines).map(x -> x.replace('\t', ' ').replace("src.shop.cart", "M")).toList();
    }

    @Test
    void aCallHasTheFullNameThatTheImportProves() {
        assertEquals(List.of("Option=click.Option", "R=shop.db.Row", "helper=src.shop.cart.helper", "get=?"), calls("""
                import click
                from shop.db import Row as R
                def helper(): pass
                click.Option()
                R()
                helper()
                {}.get()
                """));
    }

    @Test
    void aNameWithTwoMeaningsHasNoFullName() {
        assertEquals(List.of("Option=?"), calls("from click import Option\ndef f(Option):\n    Option()\n"), "parameter");
        assertEquals(List.of("Option=?"), calls("from click import Option\ndef f():\n    Option = 1\n    Option()\n"));
        assertEquals(List.of("Option=?"), calls("from click import Option\nfrom other import *\nOption()\n"), "star");
        assertEquals(List.of("Option=?"), calls("try:\n    from a import Option\nexcept E:\n    from b import Option\nOption()\n"));
        assertEquals(List.of("Option=?"), calls("from click import Option\nmatch x:\n    case Option:\n        Option()\n"));
    }

    @Test
    void anotherScopeDoesNotChangeTheMeaning() {
        assertEquals(List.of("Option=click.Option"),
                calls("from click import Option\ndef f(Option): pass\ndef g():\n    Option()\n"));
        assertEquals(List.of("Option=click.Option", "Option=?"),
                calls("def f():\n    from click import Option\n    Option()\ndef g():\n    Option()\n"));
    }

    @Test
    void aTypeInBracketsIsAUseAndNotADeclaration() {
        String code = """
                from click import Option
                class Tables:
                    short: dict[str, Option]
                def build(params: list[Option | None]) -> "Option":
                    if isinstance(params, Option):
                        Option()
                """;
        assertEquals(List.of("Option=click.Option"), calls(code).stream().filter(c -> c.startsWith("Option")).toList());
        assertEquals(List.of("hint python:type:M.Tables click.Option 3", "hint python:function:M.build click.Option 4",
                "check python:function:M.build click.Option 5"), names(code));
        assertEquals(List.of(), names("from click import Option\ndef f[Option](x: Option): pass\n"), "f declares its own");
        assertEquals(List.of(), names("from click import Option\ntype A[Option] = list[Option]\n"), "A declares its own");
    }

    @Test
    void namesWithoutACallHaveTheirForm() {
        assertEquals(List.of("decorator python:namespace:M click.pass_context 2",
                "subclass python:function:M.f click.Option 4", "name python:function:M.f click.Option 5",
                "hint python:method:M.C.m click.Option 7"), names("""
                import click
                @click.pass_context
                def f():
                    class Mine(click.Option): pass
                    g(cls=click.Option)
                class C(click.Option):
                    def m(self, x: click.Option): pass
                """));
    }
}
