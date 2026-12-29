package com.codeatlas.onboarding;

/**
 * How well a scan understood the files of one language.
 *
 * @param filesFound    files of this language in the repository
 * @param filesAnalyzed files whose content is in the model
 * @param note          what a reader must know about these numbers; empty when they need no explanation
 * @param unlinkedNote  why references of this language can stay without a link; shown only when some do
 */
record LanguageHealth(int filesFound, int filesAnalyzed, String note, String unlinkedNote) {
}
