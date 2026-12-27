package com.codeatlas.parser.treesitter;

import com.codeatlas.analysis.DeadCodeCandidate;
import com.codeatlas.core.CodeAtlasPipeline;
import com.codeatlas.core.PipelineConfig;
import com.codeatlas.core.PipelineResult;
import com.codeatlas.model.Diagnostic;
import com.codeatlas.model.RelationshipKind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Python facts after linking and analysis, where wrong names or edges become wrong findings. */
class PythonPipelineTest {

    @TempDir
    Path repo;

    private void write(String path, String content) throws IOException {
        Path file = repo.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private PipelineResult scan() {
        return CodeAtlasPipeline.withDiscoveredParsers().run(repo, PipelineConfig.defaults());
    }

    private static List<String> dead(PipelineResult result) {
        return result.analysis().deadCode().stream().map(DeadCodeCandidate::qualifiedName).sorted().toList();
    }

    @Test
    void callbacksUsedInAnotherFileAreNotDead() throws IOException {
        write("src/app/a.py", "def _cb(): pass\ndef _hook(): pass\ndef _dead(): pass\n");
        write("src/app/b.py", "from app.a import _cb\nfrom app import a\nregister(_cb, a._hook)\n");
        assertEquals(List.of("src.app.a._dead"), dead(scan()));
    }

    @Test
    void sameNameElsewhereDoesNotHideDeadCode() throws IOException {
        write("m.py", """
                class A:
                    def _run(self): pass
                class B:
                    def _run(self): pass
                    @staticmethod
                    def _s(): pass
                def _total(): pass
                def calc():
                    _total = 0
                    return _total
                """);
        assertEquals(List.of("m.A._run", "m.B._run", "m.B._s", "m._total"), dead(scan()));
    }

    @Test
    void sourceRootsDoNotCollide() throws IOException {
        write("app.py", "def _helper(): pass\n");
        write("src/app.py", "def _helper(): pass\nregister(_helper)\n");
        PipelineResult result = scan();
        assertEquals(List.of("app._helper"), dead(result));
        assertEquals(List.of(), result.model().diagnostics());
    }

    @Test
    void importsLinkByFullNameBelowTheSourceRoot() throws IOException {
        write("src/flask/app.py", "class Flask:\n    def json(self): pass\n");
        write("src/flask/json/__init__.py", "def loads(s): pass\n");
        write("use.py", "import json\nfrom json import loads\nfrom flask.app import Flask\n");
        write("use2.py", "from flask.json import loads\n");
        assertEquals(List.of("use.py>python:type:src.flask.app.Flask",
                        "use2.py>python:function:src.flask.json.loads"),
                scan().model().relationships().stream()
                        .filter(r -> r.kind() == RelationshipKind.IMPORTS && r.resolved())
                        .map(r -> r.location().orElseThrow().filePath() + ">" + r.toId()).sorted().toList());
    }

    @Test
    void propertiesAndNamesPythonCallsItselfAreNotDead() throws IOException {
        write("m.py", """
                class Choices(Enum):
                    @staticmethod
                    def _generate_next_value_(name, start, count, last): return name
                    @property
                    def _size(self): return 1
                    @_size.setter
                    def _size(self, v): pass
                    @property
                    def _len(self): return 1
                    @staticmethod
                    def _s(): pass
                    @classmethod
                    def _c(cls): pass
                """);
        write("use.py", "def f(q): return q._size + q._len\n");
        assertEquals(List.of("m.Choices._c", "m.Choices._s"), dead(scan()));
    }

    @Test
    void moduleAndPackageWithOneNameAreReported() throws IOException {
        write("app.py", "def one(): pass\n");
        write("app/__init__.py", "def two(): pass\n");
        List<Diagnostic> diagnostics = scan().model().diagnostics();
        assertEquals(1, diagnostics.size());
        assertTrue(diagnostics.get(0).message().contains("python:namespace:app"), diagnostics::toString);
    }

    @Test
    void syntaxErrorMakesTheScanPartial() throws IOException {
        write("m.py", "def good(): pass\ndef broken(:\n");
        PipelineResult result = scan();
        assertEquals(1, result.coverage().filesFailed());
        assertTrue(result.coverage().isPartial());
        assertTrue(result.model().entity("python:function:m.good").isPresent());
    }
}
