package com.codeatlas.onboarding;

/** The places in the reading order where a {@link LanguageProfile} adds its own steps. */
enum ReadingPhase {
    /** After the entry points: contracts and core code, read before any language boundary. */
    BEFORE_BOUNDARY,
    /** Core code on the far side of a language boundary. */
    AFTER_BOUNDARY,
    /** After the database tables: state that the code itself holds. */
    STATE,
    /** Last: tests that show how the code is expected to behave. */
    TESTS
}
