package com.codeatlas.onboarding;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Locks the numbers that decide the reading order. Do not change a number here only to make this
 * test pass: first check the new number with projects that nobody used to choose it.
 */
class RankingWeightsTest {

    @Test
    void theNumbersAreFrozen() {
        assertEquals(List.of(4.0, 3.0, 0.5, 400, 3.0, 0.25, 16, 3, 7, 6, 7, 4), List.of(
                RankingWeights.USED_BY, RankingWeights.USES, RankingWeights.COMPLEXITY, RankingWeights.MOST_COMPLEXITY,
                RankingWeights.PACKAGE_API, RankingWeights.PUBLIC_NAMES, RankingWeights.MANY_PUBLIC_NAMES,
                RankingWeights.FRONT_DOOR_EVERY, RankingWeights.PYTHON_FILES, RankingWeights.PYTHON_SUB_PACKAGES,
                RankingWeights.JAVA_TYPES, RankingWeights.ADA_PACKAGES));
        assertEquals(4, RankingWeights.FIRST_DOORS_WITHOUT_START);
    }

    @Test
    void theScoreUsesSquareRootsAndLimitsComplexity() {
        assertEquals(4 * 3 + 3 * 2 + 0.5 * 10, RankingWeights.core(9, 4, 100));
        assertEquals(RankingWeights.core(0, 0, 400), RankingWeights.core(0, 0, 4000));
    }
}
