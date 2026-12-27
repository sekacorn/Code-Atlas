package com.codeatlas.parser.build;

import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.PyprojectKeys;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.model.SourceLocation;
import com.codeatlas.parser.api.ParseIssue;
import com.codeatlas.parser.api.ParseRequest;
import com.codeatlas.parser.api.ParseResult;
import com.codeatlas.parser.api.RepositoryParser;
import org.tomlj.Toml;
import org.tomlj.TomlArray;
import org.tomlj.TomlParseError;
import org.tomlj.TomlParseResult;
import org.tomlj.TomlPosition;
import org.tomlj.TomlTable;
import org.tomlj.TomlVersion;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Reads the standard fields of {@code pyproject.toml}: name, description, dependencies,
 * console scripts and build backend. It runs no build and reads no other file.
 *
 * <p>The facts are attributes of one {@code PROJECT} entity, not a build module with
 * dependency edges. A Java or Ada repository can contain a {@code pyproject.toml} for a
 * helper script, and that file must not become a module or a dependency of the main system.
 *
 * <p>All text comes from the analyzed repository and is not trusted: it is made one line,
 * loses its control and invisible characters, and has a length limit.
 */
public final class PyprojectParser implements RepositoryParser {

    static final String VERSION = "1.1.0"; // 1.1.0: size limit

    /** 1 MB. Real files are much smaller, and the TOML parser needs many times the file size in memory. */
    static final int MAX_BYTES = 1024 * 1024;

    /** One file at a time: several files near the size limit could together fill the memory. */
    private static final Object TOML_LOCK = new Object();

    private static final String FILE_NAME = "pyproject.toml";
    private static final int MAX_TEXT = 200;
    private static final int MAX_ITEMS = 200;

    @Override
    public String languageId() {
        return "pyproject";
    }

    @Override
    public String displayName() {
        return "Python project file (pyproject.toml)";
    }

    @Override
    public String parserVersion() {
        return VERSION;
    }

    @Override
    public boolean supports(ParseRequest request) {
        String path = request.relativePath();
        return path.equals(FILE_NAME) || path.endsWith("/" + FILE_NAME);
    }

    @Override
    public ParseResult parse(ParseRequest request) {
        String file = request.relativePath();
        ParseResult.Builder out = ParseResult.builder(languageId(), file);
        Entity.Builder project = project(file);
        try {
            synchronized (TOML_LOCK) {
                TomlParseResult toml = Toml.parse(request.content(), TomlVersion.V1_0_0);
                if (toml.hasErrors()) {
                    TomlParseError first = toml.errors().get(0);
                    throw new IllegalArgumentException("line " + first.position().line() + ": " + first.getMessage());
                }
                new Fields(toml, project).read();
            }
        } catch (RuntimeException e) {
            // A partial result could look complete, so an invalid file gives no fields.
            out.issue(ParseIssue.error("pyproject.toml could not be parsed: " + clean(e.getMessage()), 0));
            project = project(file).attribute(PyprojectKeys.INVALID_FILE, "true");
        }
        return result(out, file, project.build());
    }

    @Override
    public Optional<ParseResult> refuse(ParseRequest request, long sizeBytes) {
        if (sizeBytes <= MAX_BYTES) {
            return Optional.empty();
        }
        String file = request.relativePath();
        ParseResult.Builder out = ParseResult.builder(languageId(), file).issue(ParseIssue.error(
                "pyproject.toml was not read: it has " + sizeBytes + " bytes, and the limit is " + MAX_BYTES, 0));
        return Optional.of(result(out, file, project(file).attribute(PyprojectKeys.TOO_LARGE, "true").build()));
    }

    private static Entity.Builder project(String file) {
        return Entity.builder(EntityKind.PROJECT, FILE_NAME)
                .qualifiedName(file).language("python").location(SourceLocation.ofFile(file));
    }

    private static ParseResult result(ParseResult.Builder out, String file, Entity entity) {
        out.entity(entity);
        out.relationship(Relationship.builder(RelationshipKind.CONTAINS, "file:" + file, entity.id()).build());
        return out.build();
    }

    /** One line without control, formatting or unassigned characters, at most {@value #MAX_TEXT} characters. */
    static String clean(String text) {
        StringBuilder out = new StringBuilder();
        String.valueOf(text).codePoints().map(c -> switch (Character.getType(c)) {
            case Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE,
                 Character.UNASSIGNED, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR,
                 Character.SPACE_SEPARATOR -> ' ';
            default -> c;
        }).forEach(out::appendCodePoint);
        String line = out.toString().trim().replaceAll(" +", " ");
        if (line.codePointCount(0, line.length()) <= MAX_TEXT) {
            return line;
        }
        return line.substring(0, line.offsetByCodePoints(0, MAX_TEXT - 3)).trim() + "...";
    }

    /** Copies the fields of one valid file. A field with a wrong type is named, never guessed. */
    private static final class Fields {

        private final TomlTable root;
        private final Entity.Builder out;
        private final List<String> invalid = new ArrayList<>();

        Fields(TomlTable root, Entity.Builder out) {
            this.root = root;
            this.out = out;
        }

        void read() {
            field(root, "build-system", PyprojectKeys.BUILD_BACKEND, TomlTable.class, build ->
                    text(build, "build-backend", PyprojectKeys.BUILD_BACKEND));
            field(root, "project", PyprojectKeys.PROJECT_TABLE, TomlTable.class, this::project);
            if (!invalid.isEmpty()) {
                out.attribute(PyprojectKeys.INVALID_FIELDS, String.join(",", invalid));
            }
        }

        private void project(TomlTable project) {
            out.attribute(PyprojectKeys.PROJECT_TABLE, "true");
            text(project, "name", PyprojectKeys.NAME);
            text(project, "description", PyprojectKeys.DESCRIPTION);
            strings(project, "dynamic", PyprojectKeys.DYNAMIC, names ->
                    out.attribute(PyprojectKeys.DYNAMIC, String.join(",", names)));
            strings(project, "dependencies", PyprojectKeys.DEPENDENCIES, all -> {
                out.attribute(PyprojectKeys.DEPENDENCY_COUNT, String.valueOf(all.size()));
                out.attribute(PyprojectKeys.DEPENDENCIES, String.join("\n", all.stream().limit(MAX_ITEMS).toList()));
            });
            field(project, "scripts", PyprojectKeys.SCRIPTS, TomlTable.class, this::scripts);
        }

        private void scripts(TomlTable scripts) {
            List<String> lines = new ArrayList<>();
            for (String command : scripts.keySet().stream().sorted().limit(MAX_ITEMS).toList()) {
                TomlPosition position = scripts.inputPositionOf(List.of(command));
                if (position != null && scripts.get(List.of(command)) instanceof String target) {
                    lines.add(position.line() + "\t" + clean(command)
                            + "\t" + clean(target));
                } else {
                    invalid.add(PyprojectKeys.SCRIPTS);
                    return;
                }
            }
            out.attribute(PyprojectKeys.SCRIPTS, String.join("\n", lines));
        }

        private void text(TomlTable table, String name, String key) {
            field(table, name, key, String.class, value -> out.attribute(key, clean(value)));
        }

        private void strings(TomlTable table, String name, String key, Consumer<List<String>> use) {
            field(table, name, key, TomlArray.class, array -> {
                if (array.toList().stream().allMatch(String.class::isInstance)) {
                    use.accept(array.toList().stream().map(v -> clean((String) v)).toList());
                } else {
                    invalid.add(key);
                }
            });
        }

        private <T> void field(TomlTable table, String name, String key, Class<T> type, Consumer<T> use) {
            Object value = table.get(List.of(name));
            if (type.isInstance(value)) {
                use.accept(type.cast(value));
            } else if (value != null) {
                invalid.add(key);
            }
        }
    }
}
