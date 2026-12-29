package com.codeatlas.onboarding.model;

import java.util.List;

/**
 * What the project file says about the project, ready to show. The text comes from the
 * analyzed repository: it is the project's own statement, and Code Atlas does not check it.
 *
 * @param name         the declared name of the project, or "" when there is none
 * @param purpose      what the project says it is, or why that is unknown; no final period
 * @param dependencies the declared dependencies, or why they are unknown; no final period
 * @param buildSystem  the build system, or "" when there is no project file
 * @param facts        one line for each field; empty when the report describes no project file
 */
public record ProjectDescription(String name, String purpose, String dependencies, String buildSystem,
                                 List<Fact> facts) {

    public static final ProjectDescription NONE = new ProjectDescription("", "", "", "", List.of());

    public ProjectDescription {
        facts = List.copyOf(facts);
    }

    public boolean isPresent() {
        return !facts.isEmpty();
    }

    /** One labelled line of the report. */
    public record Fact(String label, String value) {
    }
}
