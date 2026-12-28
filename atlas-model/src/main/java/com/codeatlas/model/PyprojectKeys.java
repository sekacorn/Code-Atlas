package com.codeatlas.model;

/**
 * Attribute keys of the {@link EntityKind#PROJECT} entity that describes one
 * {@code pyproject.toml}. A key is absent when the file does not declare the field, so a
 * reader can tell "not declared" from "declared as empty".
 */
public final class PyprojectKeys {

    /** "true" when the file is not valid TOML; then no other key is present. */
    public static final String INVALID_FILE = "invalidFile";
    /** "true" when the file is too large, so it was not read; then no other key is present. */
    public static final String TOO_LARGE = "tooLarge";
    /** "true" when the file has a {@code [project]} table. */
    public static final String PROJECT_TABLE = "projectTable";
    public static final String NAME = "projectName";
    public static final String DESCRIPTION = "projectDescription";
    /** One requirement on each line, as written. */
    public static final String DEPENDENCIES = "dependencies";
    /** The declared number, which can be larger than the number of stored lines. */
    public static final String DEPENDENCY_COUNT = "dependencyCount";
    /** One console script on each line: line number, command and target, with a tab between them. */
    public static final String SCRIPTS = "scripts";
    public static final String BUILD_BACKEND = "buildBackend";
    /** The fields that the build sets, with a comma between them, by their name in the file. */
    public static final String DYNAMIC = "dynamicFields";
    /** The keys above whose value in the file has the wrong type, with a comma between them. */
    public static final String INVALID_FIELDS = "invalidFields";

    private PyprojectKeys() {
    }
}
