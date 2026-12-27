package com.codeatlas.onboarding;

/**
 * How well a scan understood the files of one language.
 *
 * @param filesFound           files of this language in the repository
 * @param filesAnalyzed        files whose content is in the model
 * @param minResolutionPercent below this share of linked references, the scan counts as poor
 * @param note                 what a reader must know about these numbers; empty when they need no explanation
 */
record LanguageHealth(int filesFound, int filesAnalyzed, int minResolutionPercent, String note) {
}
