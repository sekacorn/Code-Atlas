package com.codeatlas.onboarding;

import com.codeatlas.model.Entity;
import com.codeatlas.tools.AtlasToolApi;
import com.codeatlas.tools.FileLinks;
import com.codeatlas.tools.Views;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Chooses the main types of a Java project for the reading order, as {@link PythonRanking} does
 * for Python files. Each source file stands for the type that has its name.
 *
 * <p>The score is {@code 4*sqrt(files that use it) + 3*sqrt(files that it uses)
 * + sqrt(complexity, at most 400)/2}. Only links between source files count. A front door is a
 * public type that tests, examples or benchmarks use. One front door comes before two other types,
 * and so on. A project with no start of its own begins with several front doors.
 *
 * <p>All links are the exact ones of {@link FileLinks}. The linked calls are not used, because the
 * linker matches calls by name and then a small type can look important.
 */
final class JavaRanking {

    /** @param usedBy for a front door, the test and example files that use it as text; otherwise null */
    record MainType(Views.EntityView type, String usedBy, int usedBySource, int uses) {
    }

    private final Map<String, Views.EntityView> typeOfFile = new TreeMap<>();
    private final Map<String, Integer> complexity = new HashMap<>();
    private final Map<String, Set<String>> outsideUsers = new HashMap<>();
    private final Map<String, Set<String>> sourceUsers = new HashMap<>();
    private final Map<String, Set<String>> uses = new HashMap<>();

    private final JavaSideCode sideCode;

    JavaRanking(AtlasToolApi api, JavaSideCode sideCode) {
        this.sideCode = sideCode;
        for (String kind : JavaProfile.TYPE_KINDS) {
            for (Views.EntityView t : api.searchEntities("", kind, "java", Integer.MAX_VALUE).value()) {
                String file = OnboardingText.fileOf(t);
                if (sideCode.isSource(file) && (file.equals(t.name() + ".java") || file.endsWith("/" + t.name() + ".java"))) {
                    typeOfFile.put(file, t);
                }
            }
        }
        for (String kind : List.of("METHOD", "CONSTRUCTOR")) {
            for (Views.EntityView m : api.searchEntities("", kind, "java", Integer.MAX_VALUE).value()) {
                complexity.merge(OnboardingText.fileOf(m), Integer.parseInt(m.attributes()
                        .getOrDefault(Entity.Attributes.CYCLOMATIC_COMPLEXITY, "0")), Integer::sum);
            }
        }
        for (FileLinks.Link l : api.getFileLinks().value().all()) {
            if (typeOfFile.containsKey(l.to())) {
                (sideCode.isSource(l.from()) ? sourceUsers : outsideUsers)
                        .computeIfAbsent(l.to(), k -> new TreeSet<>()).add(l.from());
                uses.computeIfAbsent(l.from(), k -> new TreeSet<>()).add(l.to());
            }
        }
    }

    private double score(String file) {
        return RankingWeights.core(size(sourceUsers, file), size(uses, file), complexity.getOrDefault(file, 0));
    }

    private static int size(Map<String, Set<String>> files, String file) {
        return files.getOrDefault(file, Set.of()).size();
    }

    private boolean isFrontDoor(String file) {
        return size(outsideUsers, file) > 0
                && "public".equals(typeOfFile.get(file).attributes().get(Entity.Attributes.VISIBILITY));
    }

    /**
     * At most seven types that are not in the list already.
     *
     * @param firstDoors how many front doors come before the first other type; at least 1
     */
    List<MainType> mainTypes(Set<String> notTheseIds, int firstDoors) {
        List<String> left = new ArrayList<>(typeOfFile.keySet().stream()
                .filter(f -> !notTheseIds.contains(typeOfFile.get(f).stableId()))
                .filter(f -> size(sourceUsers, f) + size(uses, f) > 0 || isFrontDoor(f))
                .sorted(Comparator.comparingDouble((String f) -> -score(f)).thenComparing(Comparator.naturalOrder()))
                .toList());
        List<MainType> out = new ArrayList<>();
        while (out.size() < RankingWeights.JAVA_TYPES && !left.isEmpty()) {
            // The sort is stable, so between two equal front doors the higher score wins.
            boolean doorIsNext = out.size() < firstDoors
                    || (out.size() - firstDoors + 1) % RankingWeights.FRONT_DOOR_EVERY == 0;
            String door = !doorIsNext ? null : left.stream()
                    .filter(this::isFrontDoor)
                    .min(Comparator.comparingInt(f -> -size(outsideUsers, f))).orElse(null);
            String file = door != null ? door : left.get(0);
            left.remove(file);
            out.add(new MainType(typeOfFile.get(file), door == null ? null : OnboardingText.usedBy(outsideUsers.get(file), f -> sideCode.of(f).word),
                    size(sourceUsers, file), size(uses, file)));
        }
        return out;
    }
}
