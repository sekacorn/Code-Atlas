package com.codeatlas.onboarding;

/**
 * The weights and list lengths of the reading order, in one place. {@code RankingWeightsTest} locks them.
 * They were chosen with practice projects. A change needs
 * a check with projects that nobody used to choose the numbers.
 */
final class RankingWeights {

    /** For the source files that use a file. */
    static final double USED_BY = 4;
    /** For the source files that a file uses. */
    static final double USES = 3;
    static final double COMPLEXITY = 0.5;
    /** More complexity than this does not make a file more important. */
    static final int MOST_COMPLEXITY = 400;
    /** For a Python file that the package file uses. */
    static final double PACKAGE_API = 3;

    /** For the public names of a front door. The files that use it have the weight 1. */
    static final double PUBLIC_NAMES = 0.25;
    static final int MANY_PUBLIC_NAMES = 16;

    /** One front door, then two core files, and so on: a reader sees how the code is used and how it works. */
    static final int FRONT_DOOR_EVERY = 3;
    /** Front doors at the start of a Java project that has no start of its own, such as a library. */
    static final int FIRST_DOORS_WITHOUT_START = 4;
    /** Python files between the package file and the command-line file. */
    static final int PYTHON_FILES = 7;
    /** Sub-packages of a large Python framework that get a front door. */
    static final int PYTHON_SUB_PACKAGES = 6;
    static final int JAVA_TYPES = 7;
    static final int ADA_PACKAGES = 4;

    private RankingWeights() {
    }

    /** The score of a Python file or a Java type. The square roots stop one utility that everything uses from winning. */
    static double core(int usedBy, int uses, int complexity) {
        return USED_BY * Math.sqrt(usedBy) + USES * Math.sqrt(uses)
                + COMPLEXITY * Math.sqrt(Math.min(complexity, MOST_COMPLEXITY));
    }
}
