package com.codeatlas.onboarding;

import com.codeatlas.model.PyprojectKeys;
import com.codeatlas.onboarding.model.ProjectDescription;
import com.codeatlas.onboarding.model.ProjectDescription.Fact;
import com.codeatlas.tools.AtlasToolApi;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The {@code pyproject.toml} in the root folder, as the scan recorded it. Each field has a
 * value, or is not declared, or has a reason why it is unknown. An unknown field is never
 * shown as zero or as empty.
 */
final class PythonProject {

    static final String FILE = "pyproject.toml";
    static final String ID = "project:" + FILE;

    /** Said of a field that a readable {@code [project]} table does not have. */
    private static final String NONE_DECLARED = "none declared";

    /** Files that can also describe a Python project, and that Code Atlas does not read. */
    private static final List<String> NOT_READ = List.of("setup.py", "setup.cfg");
    private static final int MAX_SHOWN = 15;

    /** One declared command. The target has the form {@code package.module:function}. */
    record Script(String command, String target, int line) {
    }

    private final Map<String, String> values;
    /** Why every {@code [project]} field is unknown, or "" when the file has that table. */
    private final String unread;
    private final boolean fileExists;
    private final List<String> otherFiles;

    PythonProject(AtlasToolApi api) {
        this.fileExists = exists(api, FILE);
        this.otherFiles = NOT_READ.stream().filter(f -> exists(api, f)).toList();
        this.values = api.getEntity(ID).value().map(e -> e.attributes()).orElse(Map.of());
        if (!fileExists) {
            unread = "there is no pyproject.toml in the root folder";
        } else if (api.getEntity(ID).value().isEmpty()) {
            unread = "the saved scan did not read pyproject.toml; run 'atlas onboard' with --scan";
        } else if (values.containsKey(PyprojectKeys.INVALID_FILE)) {
            unread = "pyproject.toml is not valid TOML";
        } else if (values.containsKey(PyprojectKeys.TOO_LARGE)) {
            unread = "pyproject.toml is larger than 1 MB, so it was not read";
        } else if (!values.containsKey(PyprojectKeys.PROJECT_TABLE)) {
            unread = "pyproject.toml has no [project] table";
        } else {
            unread = "";
        }
    }

    private static boolean exists(AtlasToolApi api, String file) {
        return api.getEntity("file:" + file).value().isPresent();
    }

    List<Script> scripts() {
        return lines(PyprojectKeys.SCRIPTS).stream().map(line -> line.split("\t", 3)).filter(p -> p.length == 3)
                .map(p -> new Script(p[1], p[2], Integer.parseInt(p[0]))).toList();
    }

    ProjectDescription describe() {
        List<Fact> facts = new ArrayList<>();
        if (fileExists) {
            facts.add(new Fact("Name", shown(PyprojectKeys.NAME, "name")));
            facts.add(new Fact("Description", description()
                    .map(d -> quoted(d) + " (the project's own words, not checked by Code Atlas)")
                    .orElseGet(() -> unknown(PyprojectKeys.DESCRIPTION, "description"))));
            facts.add(new Fact("Build backend", buildBackend()));
            facts.add(new Fact("Dependencies", dependencies(false)));
            facts.add(new Fact("Console scripts", scriptsLine()));
        } else {
            facts.add(new Fact("Unknown", "name, description, build backend, dependencies and console scripts, because "
                    + unread));
        }
        if (!otherFiles.isEmpty()) {
            facts.add(new Fact("Not read", String.join(" and ", otherFiles)
                    + " (Code Atlas does not read this type of file, so facts that only it declares are missing)"));
        }
        return new ProjectDescription(values.getOrDefault(PyprojectKeys.NAME, ""),
                description().map(d -> quoted(d) + " (the project's own description, not checked by Code Atlas)")
                        .orElseGet(() -> phrase("purpose", unknown(PyprojectKeys.DESCRIPTION, "description"))),
                dependencies(true),
                fileExists ? "Python project (build backend: " + buildBackend() + ")" : "", facts);
    }

    private Optional<String> description() {
        return Optional.ofNullable(values.get(PyprojectKeys.DESCRIPTION)).filter(d -> !d.isEmpty());
    }

    /** As a full line for the project section, or as a phrase with names only for the summary. */
    private String dependencies(boolean phrase) {
        if (!values.containsKey(PyprojectKeys.DEPENDENCIES)) {
            String reason = unknown(PyprojectKeys.DEPENDENCIES, "dependencies");
            return phrase ? phrase("dependencies", reason) : reason;
        }
        List<String> all = lines(PyprojectKeys.DEPENDENCIES);
        int count = Integer.parseInt(values.getOrDefault(PyprojectKeys.DEPENDENCY_COUNT, "0"));
        if (count == 0) {
            return phrase ? "pyproject.toml declares an empty dependency list" : "none (the declared list is empty)";
        }
        String shown = String.join(", ", all.stream().limit(MAX_SHOWN).map(d -> phrase ? packageName(d) : readable(d)).toList())
                + (count > MAX_SHOWN ? " and " + (count - MAX_SHOWN) + " more" : "");
        return phrase ? count + " declared dependency(ies) whose code was not scanned: " + shown : count + " declared: " + shown;
    }

    private String scriptsLine() {
        if (!values.containsKey(PyprojectKeys.SCRIPTS)) {
            return unknown(PyprojectKeys.SCRIPTS, "scripts");
        }
        List<Script> all = scripts();
        return all.isEmpty() ? "none (the declared table is empty)"
                : String.join(", ", all.stream().limit(MAX_SHOWN).map(s -> s.command() + " = " + s.target()).toList())
                + (all.size() > MAX_SHOWN ? " and " + (all.size() - MAX_SHOWN) + " more" : "");
    }

    private String buildBackend() {
        String backend = values.get(PyprojectKeys.BUILD_BACKEND);
        if (backend != null) {
            return backend;
        }
        // The backend is not in the [project] table, so a missing table is no reason here.
        boolean readable = unread.isEmpty() || unread.endsWith("table");
        return readable ? undeclared(PyprojectKeys.BUILD_BACKEND) : "unknown, because " + unread;
    }

    private static String phrase(String field, String reason) {
        return field + (reason.equals(NONE_DECLARED) ? ": " : " ") + reason;
    }

    private String shown(String key, String field) {
        return Optional.ofNullable(values.get(key)).filter(v -> !v.isEmpty()).orElseGet(() -> unknown(key, field));
    }

    private String unknown(String key, String field) {
        if (!unread.isEmpty()) {
            return "unknown, because " + unread;
        }
        if (Arrays.asList(values.getOrDefault(PyprojectKeys.DYNAMIC, "").split(",")).contains(field)) {
            return "unknown, because pyproject.toml marks it as dynamic: the build sets it";
        }
        return hasWrongType(PyprojectKeys.DYNAMIC) && !hasWrongType(key)
                ? "unknown, because the list of dynamic fields in pyproject.toml has the wrong type" : undeclared(key);
    }

    private String undeclared(String key) {
        if (hasWrongType(key)) {
            return "unknown, because its value in pyproject.toml has the wrong type";
        }
        return unread.isEmpty() ? NONE_DECLARED : "unknown, because pyproject.toml does not declare this field";
    }

    private boolean hasWrongType(String key) {
        return Arrays.asList(values.getOrDefault(PyprojectKeys.INVALID_FIELDS, "").split(",")).contains(key);
    }

    private List<String> lines(String key) {
        return values.getOrDefault(key, "").lines().toList();
    }

    /** The name at the start of a requirement such as {@code click>=8.1}. */
    private static String packageName(String requirement) {
        int end = 0;
        while (end < requirement.length() && (Character.isLetterOrDigit(requirement.charAt(end))
                || "-_.".indexOf(requirement.charAt(end)) >= 0)) {
            end++;
        }
        return end == 0 ? requirement : requirement.substring(0, end);
    }

    /** {@code idna>=2.5,<4} as {@code idna (>=2.5,<4)}, because a version range can contain a comma. */
    private static String readable(String requirement) {
        String name = packageName(requirement);
        String rest = requirement.substring(name.length()).replaceFirst("^\\s*;?\\s*", "");
        return rest.isEmpty() ? name : name + " (" + rest + ")";
    }

    private static String quoted(String text) {
        return "\"" + text + "\"";
    }
}
