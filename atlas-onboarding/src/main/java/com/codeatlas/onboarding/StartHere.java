package com.codeatlas.onboarding;

import com.codeatlas.onboarding.model.Completeness;
import com.codeatlas.onboarding.model.OnboardingResult;
import com.codeatlas.onboarding.model.ReadingRecommendation;
import com.codeatlas.onboarding.model.RepositoryIntake;
import com.codeatlas.tools.AtlasToolApi;
import com.codeatlas.tools.Views;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * What the first page of the explorer shows. The reading path is the one of the onboarding
 * report: the same steps, in the same order, with the same numbers. This class only puts
 * the steps that answer the same question together.
 *
 * @param project   the name of the project and what its project file says
 * @param status    what the scan read, in plain sentences
 * @param path      the reading path
 * @param examples  the example files of the described languages, by path
 * @param tests     the test files of the described languages, by path
 * @param notShown  languages that have files here but no place in the reading path
 */
public record StartHere(RepositoryIntake project, ScanStatus status, List<Group> path,
                        List<String> examples, List<String> tests, List<String> notShown) {

    /** Many Java projects have a package such as "com.example". This name does not make the code an example. */
    private static final Pattern PACKAGE_NAMED_EXAMPLE = Pattern.compile("(^|/)(?:com|org|net)/example(?=/)");
    private static final Set<String> TEST_FOLDERS = Set.of("test", "tests", "testsuite");

    public StartHere {
        path = List.copyOf(path);
        examples = List.copyOf(examples);
        tests = List.copyOf(tests);
        notShown = List.copyOf(notShown);
    }

    /** Steps that follow each other and answer the same question. */
    public record Group(String question, List<Step> steps) {
        public Group {
            steps = List.copyOf(steps);
        }
    }

    /**
     * One step of the reading path.
     *
     * @param number   its number in the onboarding report
     * @param targetId the entity to open, or "" when the scan has no such entity
     * @param file     the file to read, or "" when that is unknown
     * @param test     whether the file is a test, decided from its path
     */
    public record Step(int number, String targetId, String name, String file, String reason, boolean test) {
    }

    /** @throws IllegalStateException when onboarding could not prepare one of the parts */
    public static StartHere of(AtlasToolApi api, OnboardingResult result) {
        result.stages().stream().filter(s -> s.completeness() == Completeness.FAILED).findFirst().ifPresent(s -> {
            throw new IllegalStateException(s.name() + " failed: " + String.join("; ", s.warnings()));
        });
        Set<String> languages = LanguageProfiles.active(api).stream().map(LanguageProfile::language)
                .collect(Collectors.toSet());
        List<String> files = api.getFileResults().value().stream().filter(f -> languages.contains(f.language()))
                .map(Views.FileResult::path).toList();
        return new StartHere(result.intake(), ScanStatus.of(api, result.scanHealth()),
                groups(api, result.readingOrder()),
                files.stream().filter(StartHere::isExample).toList(),
                files.stream().filter(StartHere::isTest).toList(), OnboardingService.languagesNotShown(api));
    }

    private static List<Group> groups(AtlasToolApi api, List<ReadingRecommendation> order) {
        List<Group> groups = new ArrayList<>();
        List<Step> steps = new ArrayList<>();
        for (int i = 0; i < order.size(); i++) {
            ReadingRecommendation r = order.get(i);
            steps.add(step(api, r));
            if (i + 1 == order.size() || !order.get(i + 1).questionAnswered().equals(r.questionAnswered())) {
                groups.add(new Group(r.questionAnswered(), steps));
                steps.clear();
            }
        }
        return groups;
    }

    private static Step step(AtlasToolApi api, ReadingRecommendation r) {
        Optional<Views.EntityView> entity = api.getEntity(r.targetId()).value();
        String file = entity.map(OnboardingText::fileOf).orElse("");
        return new Step(r.order(), entity.isPresent() ? r.targetId() : "", r.displayName(), file, r.reason(),
                isTest(file));
    }

    /** A file in an example folder. A folder below "src" is a package, such as "org/example", and does not count. */
    public static boolean isExample(String path) {
        int source = ("/" + path).indexOf("/src/");
        String start = source < 0 ? path : path.substring(0, source);
        return !isTest(path) && FileRole.of(PACKAGE_NAMED_EXAMPLE.matcher(start).replaceAll("$1")) == FileRole.EXAMPLE;
    }

    /**
     * A file in a folder with the name "test" or "tests", or with the name of a Python test. The
     * main source folder of Maven and Gradle has no tests, only packages that can have such a name.
     */
    public static boolean isTest(String path) {
        if (("/" + path).contains("/src/main/")) {
            return false;
        }
        String[] parts = path.replace('\\', '/').toLowerCase(Locale.ROOT).split("/");
        return Arrays.stream(parts, 0, parts.length - 1).anyMatch(TEST_FOLDERS::contains)
                || FileRole.of(path) == FileRole.TEST;
    }
}
