package com.codeatlas.onboarding;

import java.util.List;

/** The languages that onboarding can describe, in report order. */
final class LanguageProfiles {

    static final List<LanguageProfile> ALL = List.of(new JavaProfile(), new AdaProfile());

    private LanguageProfiles() {
    }

    static boolean covers(String language) {
        return ALL.stream().anyMatch(p -> p.language().equals(language));
    }
}
