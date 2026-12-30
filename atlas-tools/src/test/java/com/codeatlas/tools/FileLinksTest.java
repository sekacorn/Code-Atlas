package com.codeatlas.tools;

import com.codeatlas.core.CodeAtlasPipeline;
import com.codeatlas.core.PipelineConfig;
import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.EvidenceKeys;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.model.SoftwareModel;
import com.codeatlas.model.SourceLocation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A link between two files is a fact. A name that can mean two things gives no link. */
class FileLinksTest {

    @TempDir
    Path work;

    /** Scans the files and returns each link as "from -> to KIND name:line". */
    private List<String> scan(Map<String, String> sources) throws IOException {
        Path repo = Files.createTempDirectory(work, "repo");
        for (Map.Entry<String, String> source : sources.entrySet()) {
            Path file = repo.resolve(source.getKey());
            Files.createDirectories(file.getParent());
            Files.writeString(file, source.getValue());
        }
        Path index = Files.createTempDirectory(work, "index").resolve("atlas");
        CodeAtlasPipeline.withDiscoveredParsers().run(repo, PipelineConfig.builder().indexPath(index).build());
        try (AtlasToolApi api = AtlasToolApi.open(index)) {
            FileLinks links = api.getFileLinks().value();
            links.all().forEach(l -> assertEquals(List.of(l),
                    links.usedBy(l.to()).stream().filter(b -> b.from().equals(l.from())).toList()));
            return texts(links);
        }
    }

    private static List<String> texts(FileLinks links) {
        return links.all().stream().flatMap(l -> l.reasons().stream()
                .map(r -> l.from() + " -> " + l.to() + " " + r.kind() + " " + r.name() + ":" + r.line())).toList();
    }

    // ---- Java ----

    @Test
    void aJavaImportAndATypeOfTheSamePackageAreLinks() throws IOException {
        assertEquals(List.of(
                "a/Shop.java -> a/Cart.java SAME_PACKAGE Cart:0",
                "a/Shop.java -> b/Item.java IMPORT b.Item:0",
                "a/Shop.java -> b/Rules.java IMPORT b.Rules.LIMIT:0"), scan(new TreeMap<>(Map.of(
                "a/Shop.java", """
                        package a;
                        import b.Item;
                        import java.util.List;
                        import static b.Rules.LIMIT;
                        class Shop { Cart cart; Item item; List<Item> all; }
                        """,
                "a/Cart.java", "package a;\nclass Cart { }\n",
                "b/Item.java", "package b;\npublic class Item { }\n",
                "b/Rules.java", "package b;\npublic class Rules { public static final int LIMIT = 1; }\n"))));
    }

    @Test
    void aJavaMethodWithTheSameNameIsNoLink() throws IOException {
        assertEquals(List.of(), scan(Map.of(
                "a/Shop.java", "package a;\nclass Shop { void run(Runnable r) { r.close(); } }\n",
                "b/Door.java", "package b;\npublic class Door { public void close() { } }\n")));
    }

    @Test
    void aJavaNameThatAnImportOrANestedTypeHidesIsNoLink() throws IOException {
        assertEquals(List.of(), scan(Map.of(
                "a/Shop.java", "package a;\nimport java.util.List;\nclass Shop { List all; Builder b; }\n",
                "a/List.java", "package a;\nclass List { }\n",
                "a/Builder.java", "package a;\nclass Builder { }\n",
                "a/Base.java", "package a;\nclass Base { static class Builder { } }\n")));
    }

    @Test
    void aJavaTypeThatTwoFilesDeclareIsNoLink() throws IOException {
        assertEquals(List.of(), scan(Map.of(
                "one/a/Item.java", "package a;\npublic class Item { Other other; }\n",
                "two/a/Item.java", "package a;\npublic class Item { }\n",
                "one/a/Other.java", "package a;\npublic class Other { Item item; }\n",
                "one/b/Shop.java", "package b;\nimport a.Item;\nclass Shop { Item item; }\n")));
    }

    @Test
    void aJavaImportOfAWholePackageIsNoLink() throws IOException {
        assertEquals(List.of(), scan(Map.of(
                "a/Shop.java", "package a;\nimport b.*;\nclass Shop { Item item; }\n",
                "b/Item.java", "package b;\npublic class Item { }\n")));
    }

    // ---- Ada ----

    @Test
    void anAdaWithClauseLinksToTheSpecificationAndABodyToItsOwn() throws IOException {
        assertEquals(List.of(
                "main.adb -> nav-route.ads IMPORT Nav.Route:2",
                "nav-route.adb -> nav-route.ads SPECIFICATION Nav.Route:0"), scan(Map.of(
                "main.adb", "with Ada.Text_IO;\nwith Nav.Route;\nprocedure Main is\nbegin\n   null;\nend Main;\n",
                "nav-route.ads", "package Nav.Route is\n   procedure Go;\nend Nav.Route;\n",
                "nav-route.adb", "package body Nav.Route is\n   procedure Go is\n   begin\n      null;\n   end Go;\n"
                        + "end Nav.Route;\n")));
    }

    @Test
    void anAdaWithClauseLinksToAChildSubprogram() throws IOException {
        assertEquals(List.of("main.adb -> nav-go.adb IMPORT Nav.Go:1"), scan(Map.of(
                "main.adb", "with Nav.Go;\nprocedure Main is\nbegin\n   Nav.Go;\nend Main;\n",
                "nav-go.adb", "procedure Nav.Go is\nbegin\n   null;\nend Nav.Go;\n",
                "other.adb", "procedure Go is\nbegin\n   null;\nend Go;\n")));
    }

    @Test
    void anAdaUnitWithTwoSpecificationsIsNoLink() throws IOException {
        assertEquals(List.of(), scan(Map.of(
                "main.adb", "with Host;\nprocedure Main is\nbegin\n   null;\nend Main;\n",
                "unix/host.ads", "package Host is\nend Host;\n",
                "win/host.ads", "package Host is\nend Host;\n")));
    }

    @Test
    void aShortenedAdaNameAndAnAspectAreNoLinks() throws IOException {
        assertEquals(List.of(), scan(Map.of(
                "tools-sort.ads", "function Tools.Sort (Left : Integer) return Integer;\n",
                "inline.ads", "package Inline is\nend Inline;\n",
                "main.adb", "with Tools;\nprocedure Main is\n   procedure Fast\n     with Inline;\nbegin\n   null;\nend Main;\n")));
    }

    // ---- Python: the default build has no Python parser, so the facts are written here ----

    private static List<String> python(List<String> files, String... imports) {
        SoftwareModel model = new SoftwareModel();
        files.forEach(f -> model.addEntity(Entity.builder(EntityKind.FILE, f).qualifiedName(f).language("python")
                .location(SourceLocation.ofFile(f)).build()));
        for (String text : imports) {
            String[] parts = text.split(" ");
            model.addRelationship(Relationship.builder(RelationshipKind.IMPORTS, "file:" + parts[0], parts[1])
                    .resolved(false).location(SourceLocation.of(parts[0], 7, 7))
                    .attribute(EvidenceKeys.TYPE_NAME, parts[1]).build());
        }
        return texts(FileLinks.of(model));
    }

    @Test
    void aPythonImportOfAModuleOrOfANameInItIsALink() {
        assertEquals(List.of(
                "src/shop/app.py -> src/shop/__init__.py IMPORT shop:7",
                "src/shop/app.py -> src/shop/db.py IMPORT src.shop.db.connect:7",
                "tests/test_app.py -> src/shop/app.py IMPORT shop.app.App:7"),
                python(List.of("src/shop/__init__.py", "src/shop/app.py", "src/shop/db.py", "tests/test_app.py"),
                        "src/shop/app.py src.shop.db.connect", "src/shop/app.py shop", "src/shop/app.py json",
                        "tests/test_app.py shop.app.App", "tests/test_app.py shop.app.App.name"));
    }

    @Test
    void aPythonFolderThatIsNoPackageCanHideALibraryAndIsNoLink() {
        assertEquals(List.of(), python(List.of("docker/run.py", "docker/client.py", "a.py"),
                "docker/run.py docker.client", "a.py docker.client"));
    }

    @Test
    void aPythonFileCanUseItsOwnPackageBelowAPlainFolder() {
        assertEquals(List.of("tests/shop/tests.py -> tests/shop/models.py IMPORT tests.shop.models.Item:7"),
                python(List.of("tests/shop/__init__.py", "tests/shop/models.py", "tests/shop/tests.py", "tests/x.py"),
                        "tests/shop/tests.py tests.shop.models.Item", "tests/x.py shop.models.Item"));
    }

    @Test
    void aPlainPythonFolderInsideARegularPackageIsCertain() {
        assertEquals(List.of("src/shop/app.py -> src/shop/core/app.py IMPORT src.shop.core.app.App:7",
                        "tests/test_app.py -> src/shop/core/app.py IMPORT shop.core.app.App:7"),
                python(List.of("src/shop/__init__.py", "src/shop/app.py", "src/shop/core/app.py", "tests/test_app.py"),
                        "src/shop/app.py src.shop.core.app.App", "tests/test_app.py shop.core.app.App"));
    }

    @Test
    void aPythonNameWithTwoPossibleFilesIsNoLink() {
        assertEquals(List.of(), python(
                List.of("shop/__init__.py", "src/shop/__init__.py", "a.py", "b.py", "b/__init__.py",
                        "util.py", "sub/util.py", "sub/c.py"),
                "a.py shop.Cart", "a.py b.run", "sub/c.py util.run"));
    }

    @Test
    void aPythonProjectInsideTheRepositoryIsNotVisibleFromOutside() {
        assertEquals(List.of("fixtures/one/run.py -> fixtures/one/src/flask/__init__.py IMPORT flask.Flask:7"),
                python(List.of("fixtures/one/src/flask/__init__.py", "fixtures/one/run.py", "app.py"),
                        "app.py flask.Flask", "fixtures/one/run.py flask.Flask"));
    }
}
