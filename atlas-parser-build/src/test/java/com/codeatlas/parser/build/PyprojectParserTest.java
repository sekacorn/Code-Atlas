package com.codeatlas.parser.build;

import com.codeatlas.model.Entity;
import com.codeatlas.model.PyprojectKeys;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.parser.api.ParseRequest;
import com.codeatlas.parser.api.ParseResult;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PyprojectParserTest {

    private static ParseRequest request(String path, String toml) {
        return new ParseRequest(path, Path.of(path), toml, "hash", "toml");
    }

    private static Map<String, String> read(String toml) {
        ParseResult r = new PyprojectParser().parse(request("pyproject.toml", toml));
        assertFalse(r.hasErrors(), r.issues().toString());
        return r.entities().get(0).attributes();
    }

    @Test
    void readsTheStandardFieldsWithTheLineOfEachScript() {
        assertEquals(Map.of(
                PyprojectKeys.PROJECT_TABLE, "true", PyprojectKeys.NAME, "Shop",
                PyprojectKeys.DESCRIPTION, "A small shop.", PyprojectKeys.BUILD_BACKEND, "flit_core.buildapi",
                PyprojectKeys.DEPENDENCY_COUNT, "2", PyprojectKeys.DEPENDENCIES, "click>=8.1\ntzdata; sys_platform == 'win32'",
                PyprojectKeys.DYNAMIC, "version",
                PyprojectKeys.SCRIPTS, "12\tshop\tshop.cli:main\n11\tshop-admin\tshop.admin:run"), read("""
                [project]
                name = "Shop"
                description = "A small shop."
                dynamic = ["version"]
                dependencies = [
                    "click>=8.1",  # a comment, which a text search could read wrongly
                    "tzdata; sys_platform == 'win32'",
                ]

                [project.scripts]
                shop-admin = "shop.admin:run"
                "shop" = 'shop.cli:main'

                [build-system]
                build-backend = "flit_core.buildapi"
                """));
    }

    @Test
    void aMissingFieldIsAbsentAndAnEmptyListIsZero() {
        assertEquals(Map.of(PyprojectKeys.PROJECT_TABLE, "true", PyprojectKeys.NAME, "a"),
                read("[project]\nname = \"a\"\n"));
        assertEquals("0", read("[project]\ndependencies = []\n").get(PyprojectKeys.DEPENDENCY_COUNT));
        assertEquals(Map.of(), read("[tool.black]\nline-length = 100\n"));
    }

    @Test
    void aWrongTypeIsNamedAndNotGuessed() {
        assertEquals(Map.of(PyprojectKeys.PROJECT_TABLE, "true", PyprojectKeys.INVALID_FIELDS,
                        "projectName,dependencies,scripts"),
                read("[project]\nname = 3\ndependencies = [\"a\", 1]\n[project.scripts]\nx = 1\n"));
        assertEquals(Map.of(PyprojectKeys.INVALID_FIELDS, "projectTable"), read("project = 1\n"));
    }

    @Test
    void invalidTomlFailsWithoutPartialFacts() {
        for (String toml : new String[] {"[project]\nname = \"a\"\ndescription = \n", "a = " + "[".repeat(50_000)}) {
            ParseResult r = new PyprojectParser().parse(request("pyproject.toml", toml));
            assertTrue(r.hasErrors());
            assertEquals(Map.of(PyprojectKeys.INVALID_FILE, "true"), r.entities().get(0).attributes());
        }
    }

    @Test
    void untrustedTextIsOneShortVisibleLine() {
        String description = read("[project]\ndescription = \"\"\"a\nb\\t\\u001b[31mred\\u202Eevil\\u200B  c\"\"\"\n")
                .get(PyprojectKeys.DESCRIPTION);
        assertEquals("a b [31mred evil c", description);
        String longText = read("[project]\ndescription = \"" + "\uD83D\uDE00".repeat(500) + "\"\n")
                .get(PyprojectKeys.DESCRIPTION);
        assertEquals(200, longText.codePointCount(0, longText.length()));
        assertTrue(longText.endsWith("\uD83D\uDE00..."), "a character pair is not cut in half");
    }

    @Test
    void aProjectFileIsNotABuildModuleAndHasNoDependencyEdges() {
        PyprojectParser parser = new PyprojectParser();
        assertTrue(parser.supports(request("tools/pyproject.toml", "")));
        assertFalse(parser.supports(request("my-pyproject.toml", "")));
        ParseResult r = parser.parse(request("tools/pyproject.toml", "[project]\ndependencies = [\"a\"]\n"));
        Entity project = r.entities().get(0);
        assertEquals("project:tools/pyproject.toml", project.id());
        assertEquals(1, r.relationships().size());
        assertEquals(RelationshipKind.CONTAINS, r.relationships().get(0).kind());
    }
}
