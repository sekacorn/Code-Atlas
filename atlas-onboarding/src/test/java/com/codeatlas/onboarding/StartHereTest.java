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

    @Test
    void aTestIsKnownByItsPath() {
        assertTrue(StartHere.isTest("src/test/java/com/example/PetClinicIntegrationTests.java"));
        assertTrue(StartHere.isTest("tests/test_core.py"));
        assertTrue(StartHere.isTest("testsuite/core/main.adb"));
        assertTrue(StartHere.isTest("examples/tutorial/tests/test_blog.py"));
        assertTrue(StartHere.isTest("src/pkg/test_thing.py"));
        assertFalse(StartHere.isTest("src/main/java/com/example/Contest.java"));
        assertFalse(StartHere.isTest("src/main/java/com/example/test/Runner.java"));
        assertFalse(StartHere.isTest("src/testing.py"));
        assertFalse(StartHere.isTest(""));
    }

    @Test
    void anExampleIsInAnExampleFolderAndNotInAPackageWithThatName() {
        assertTrue(StartHere.isExample("examples/aliases/aliases.py"));
        assertTrue(StartHere.isExample("samples/shop/src/main/java/com/example/Shop.java"));
        assertFalse(StartHere.isExample("src/main/java/org/springframework/samples/petclinic/Owner.java"));
        assertFalse(StartHere.isExample("examples/tutorial/tests/test_blog.py"));
        assertFalse(StartHere.isExample("src/click/core.py"));
        assertFalse(StartHere.isExample("java/com/example/mission/Runner.java"));
        assertTrue(StartHere.isExample("examples/com/example/Runner.java"));
    }
}
