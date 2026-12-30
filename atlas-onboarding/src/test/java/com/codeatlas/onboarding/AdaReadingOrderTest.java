package com.codeatlas.onboarding;

import com.codeatlas.onboarding.model.CentralComponentSummary;
import com.codeatlas.onboarding.model.OnboardingOptions;
import com.codeatlas.onboarding.model.OnboardingResult;
import com.codeatlas.onboarding.model.ReadingRecommendation;
import com.codeatlas.tools.AtlasToolApi;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Ada: only real programs are starts, tests and examples are apart, and packages follow their use. */
class AdaReadingOrderTest {

    @TempDir
    Path work;

    private Path repo;

    @BeforeEach
    void library() throws IOException {
        repo = work.resolve("repo");
        file("src/run_all.adb", """
                with Big;
                procedure Run_All is
                begin
                   Big.One;
                end Run_All;
                """);
        // The largest package, which no test uses.
        file("src/big.ads", """
                package Big is
                   Level : Integer := 0;
                   procedure One;
                   procedure Two;
                   procedure Three;
                end Big;
                """);
        file("src/small.ads", """
                package Small is
                   procedure Go;
                end Small;
                """);
        file("testsuite/check_small.adb", """
                with Small;
                procedure Check_Small is
                begin
                   Small.Go;
                end Check_Small;
                """);
        file("testsuite/helper.ads", """
                package Helper is
                   Count : Integer := 0;
                end Helper;
                """);
        file("examples/show_small.adb", """
                with Small;
                procedure Show_Small is
                begin
                   Small.Go;
                end Show_Small;
                """);
    }

    private void file(String path, String text) throws IOException {
        Path file = repo.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private OnboardingResult onboard() throws IOException {
        var scanned = OnboardingTestSupport.scan(repo, work.resolve("index").resolve("atlas"));
        try (AtlasToolApi api = scanned.api()) {
            return new OnboardingService(api, OnboardingOptions.forRepository("lib", "test"), scanned.coverage()).run();
        }
    }

    private static List<String> starts(OnboardingResult r) {
        return r.entryPoints().stream().map(e -> e.type() + ": " + e.displayName()).toList();
    }

    @Test
    void programsInTestsAndExamplesAreMarkedAndComeLast() throws IOException {
        assertEquals(List.of("Ada main procedure (inferred): Run_All",
                "Ada main procedure (inferred) in an example: Show_Small",
                "Ada main procedure (inferred) in a test: Check_Small"), starts(onboard()));
    }

    @Test
    void aSpecificationAOneLineInstanceAndALaterUnitAreNoPrograms() throws IOException {
        file("src/only_spec.ads", "procedure Only_Spec;\n");
        file("src/release.adb", "procedure Release is new Big.Free (Integer);\n");
        file("src/first.adb", """
                procedure First is
                begin
                   null;
                end First;

                procedure Second is
                begin
                   null;
                end Second;
                """);
        List<String> inferred = starts(onboard()).stream().filter(s -> !s.contains(" in a")).toList();
        assertEquals(List.of("Ada main procedure (inferred): First", "Ada main procedure (inferred): Run_All"), inferred);
    }

    @Test
    void thePackageThatTestsAndExamplesUseComesBeforeALargerOne() throws IOException {
        List<ReadingRecommendation> order = onboard().readingOrder();
        assertEquals(List.of("Run_All", "Small", "Big", "Big.Level", "Show_Small", "testsuite/check_small.adb"),
                order.stream().map(ReadingRecommendation::displayName).limit(6).toList());
        assertEquals("Front door - used by 2 test and example files.", order.get(1).reason());
        assertEquals("Core Ada package - a primary unit of the Ada side.", order.get(2).reason());
    }

    @Test
    void stateOfExamplesIsLeftOutOfTheListTheMostUsedItemsAndTheQuestion() throws IOException {
        // The names sort before Big.Level, so they would come first in each list.
        file("examples/args.ads", """
                package Args is
                   Parser : Integer := 0;
                end Args;
                """);
        file("examples/use_args.adb", """
                with Args;
                procedure Use_Args is
                begin
                   Args.Parser := 1;
                end Use_Args;
                """);
        OnboardingResult r = onboard();
        assertTrue(r.readingOrder().stream().noneMatch(s -> s.displayName().equals("Args.Parser")));
        assertTrue(r.readingOrder().stream().anyMatch(s -> s.displayName().equals("Big.Level")));
        assertFalse(r.orientation().toString().contains("Args.Parser"), r.orientation().toString());
        assertTrue(r.orientation().toString().contains("Big.Level"), r.orientation().toString());
        assertTrue(r.expertQuestions().stream().anyMatch(q -> q.question().contains("package state Big.Level")),
                r.expertQuestions().toString());
    }

    @Test
    void stateAndPackagesOfTestsAreLeftOut() throws IOException {
        OnboardingResult r = onboard();
        assertTrue(r.readingOrder().stream().noneMatch(s -> s.displayName().startsWith("Helper")));
        assertTrue(r.centralComponents().stream().map(CentralComponentSummary::displayName)
                .noneMatch(c -> c.startsWith("Helper")));
    }
}
