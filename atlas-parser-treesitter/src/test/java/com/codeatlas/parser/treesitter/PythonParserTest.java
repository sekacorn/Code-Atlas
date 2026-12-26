package com.codeatlas.parser.treesitter;

import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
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
        Entity type = entity(r, "python:type:app.service.Service");
        assertEquals(1, type.location().orElseThrow().startLine());
        Entity run = entity(r, "python:method:app.service.Service.run");
        assertEquals(EntityKind.METHOD, run.kind());
        assertEquals(2, run.location().orElseThrow().startLine());
        assertEquals(4, run.location().orElseThrow().endLine());
        assertEquals("3", run.attributes().get(Entity.Attributes.CYCLOMATIC_COMPLEXITY));
        entity(r, "python:function:app.service.main");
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
    void syntaxErrorIsAWarningAndGoodCodeSurvives() {
        ParseResult r = parse("m.py", "def good():\n    pass\n\ndef broken(:\n");
        entity(r, "python:function:m.good");
        assertFalse(r.hasErrors());
        assertEquals(ParseIssue.Severity.WARNING, r.issues().get(0).severity());
        assertEquals(4, r.issues().get(0).line());
    }

    /** The timeout guards against quadratic tree walks, not only against hangs. */
    @Test
    @Timeout(20)
    void hostileInputNeverThrowsOrStalls() {
        parse("m.py", "");
        parse("m.py", "x = " + "(".repeat(50_000));
        parse("m.py", "x = " + "[".repeat(20_000) + "]".repeat(20_000));
        parse("m.py", "x = [" + "1, ".repeat(100_000) + "]\n");
        parse("m.py", "bad = '\uD800'\n");
    }

    @Test
    void parallelParsesGiveIdenticalResults() {
        String source = "class A:\n    def f(self): g()\n".repeat(50);
        List<Integer> sizes = IntStream.range(0, 400).parallel()
                .mapToObj(i -> parse("m.py", source).relationships().size()).distinct().toList();
        assertEquals(1, sizes.size());
    }
}
