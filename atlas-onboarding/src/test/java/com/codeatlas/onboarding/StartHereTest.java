package com.codeatlas.onboarding;

import com.codeatlas.onboarding.model.OnboardingOptions;
import com.codeatlas.onboarding.model.OnboardingResult;
import com.codeatlas.onboarding.model.ReadingRecommendation;
import com.codeatlas.tools.AtlasToolApi;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The first page of the explorer shows the reading order of the report and changes nothing in it. */
class StartHereTest {

    @TempDir
    Path work;

    @Test
    void theStepsAreTheReadingOrderOfTheReport() throws IOException {
        try (AtlasToolApi api = PythonFacts.index(work, PythonFacts.flask())) {
            OnboardingResult result = new OnboardingService(api, OnboardingOptions.forRepository("flask", "test"),
                    OnboardingTestSupport.savedCoverage(work.resolve("atlas"))).run();
            StartHere start = StartHere.of(api, result);

            List<StartHere.Step> steps = start.path().stream().flatMap(g -> g.steps().stream()).toList();
            assertFalse(steps.isEmpty());
            assertEquals(result.readingOrder().stream().map(r -> r.order() + " " + r.displayName() + " " + r.reason())
                    .toList(), steps.stream().map(s -> s.number() + " " + s.name() + " " + s.reason()).toList());
            List<String> questions = new ArrayList<>();
            for (ReadingRecommendation r : result.readingOrder()) {
                if (questions.isEmpty() || !questions.get(questions.size() - 1).equals(r.questionAnswered())) {
                    questions.add(r.questionAnswered());
                }
            }
            assertEquals(questions, start.path().stream().map(StartHere.Group::question).toList());

            assertTrue(steps.stream().anyMatch(s -> s.test() && s.file().startsWith("tests/")));
            assertTrue(steps.stream().noneMatch(s -> s.test() && s.file().startsWith("src/")));
            assertTrue(start.examples().stream().allMatch(f -> f.startsWith("examples/")), start.examples()::toString);
            assertFalse(start.tests().isEmpty());
        }
    }
}
