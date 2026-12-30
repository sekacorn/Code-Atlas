package com.codeatlas.onboarding;

import com.codeatlas.model.EntityKind;
import com.codeatlas.onboarding.model.EntryPointCategory;
import com.codeatlas.onboarding.model.EntryPointSummary;
import com.codeatlas.onboarding.model.EvidenceRef;
import com.codeatlas.tools.AtlasToolApi;
import com.codeatlas.tools.FileRole;
import com.codeatlas.tools.Views;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Finds where Python code starts, from the structure that the parser recorded. The
 * parser does not record {@code if __name__ == "__main__"} itself, so a main function
 * is inferred from a call outside any function.
 */
final class PythonEntryPoints {

    /** Names that create a web application, and the framework that a file must import for each. */
    private static final Map<String, String> WEB_APPS = Map.of(
            "Flask", "flask", "Quart", "quart", "Bottle", "bottle",
            "FastAPI", "fastapi", "Starlette", "starlette", "Sanic", "sanic",
            "get_wsgi_application", "django", "get_asgi_application", "django");

    private static final String CONSOLE_SCRIPT = "Console script (pyproject.toml)";

    private final AtlasToolApi api;
    private final PythonCode code;
    private final List<Call> calls = new ArrayList<>();

    PythonEntryPoints(AtlasToolApi api) {
        this.api = api;
        this.code = new PythonCode(api);
        TreeSet<String> wanted = new TreeSet<>(WEB_APPS.keySet());
        wanted.add("main");
        // A call is either linked to one target, or listed as unresolved; both count.
        api.getUnresolvedReferences(Integer.MAX_VALUE).value().stream()
                .filter(u -> u.kind().equals("CALLS") && wanted.contains(u.targetName()))
                .forEach(u -> calls.add(new Call(u.fromId(), u.targetName(), u.location())));
        for (EntityKind kind : List.of(EntityKind.CLASS, EntityKind.FUNCTION)) {
            PythonCode.search(api, kind).stream().filter(e -> wanted.contains(e.name())).forEach(target ->
                    api.getCallers(target.stableId(), Integer.MAX_VALUE).value().forEach(caller ->
                            calls.add(new Call(caller.entity().stableId(), target.name(), caller.edge().evidence()))));
        }
    }

    List<EntryPointSummary> find() {
        List<EntryPointSummary> out = new ArrayList<>();
        Set<String> declared = consoleScripts(out);
        commands(out);
        mainFunctions(out, declared);
        webApps(out);
        packageApis(out);
        return out;
    }

    /** The commands that pyproject.toml installs. Returns the ids of the functions that they run. */
    private Set<String> consoleScripts(List<EntryPointSummary> out) {
        Set<String> linked = new TreeSet<>();
        for (PythonProject.Script script : new PythonProject(api).scripts()) {
            EvidenceRef declaration = new EvidenceRef(PythonProject.ID, PythonProject.FILE + ":" + script.line());
            List<Views.EntityView> targets = functionsNamed(script.target());
            if (targets.size() == 1) {
                Views.EntityView target = targets.get(0);
                linked.add(target.stableId());
                out.add(new EntryPointSummary(target.stableId(), script.command() + " -> "
                        + PythonCode.importName(target.qualifiedName(), OnboardingText.fileOf(target)), "python",
                        EntryPointCategory.MAIN, CONSOLE_SCRIPT, target.location(),
                        List.of(declaration, OnboardingText.ref(target)),
                        "High - pyproject.toml declares it, and the function is in the scan", "DISCOVERED"));
            } else {
                String problem = code.parsed() ? targets.isEmpty() ? "that function was not found"
                        : targets.size() + " functions match" : "Python was not analyzed, so the function was not checked";
                out.add(new EntryPointSummary(PythonProject.ID, script.command() + " -> " + script.target() + "; "
                        + problem, "python", EntryPointCategory.MAIN, CONSOLE_SCRIPT, declaration.location(),
                        List.of(declaration), "Medium - pyproject.toml declares it, but " + problem, "UNRESOLVED"));
            }
        }
        return linked;
    }

    /** The source function that {@code package.module:name} means, also when the module only imports it. */
    private List<Views.EntityView> functionsNamed(String target) {
        int colon = target.indexOf(':');
        if (colon < 0) {
            return List.of();
        }
        String attribute = target.substring(colon + 1).replaceFirst("\\[.*", "").trim(); // drops "[extra]"
        String name = target.substring(0, colon).trim() + "." + attribute;
        Map<String, List<Views.EntityView>> byName = new TreeMap<>();
        for (EntityKind kind : List.of(EntityKind.FUNCTION, EntityKind.CLASS, EntityKind.METHOD)) {
            for (Views.EntityView e : PythonCode.search(api, kind)) {
                String file = OnboardingText.fileOf(e);
                if (FileRole.of(file) == FileRole.SOURCE) {
                    byName.computeIfAbsent(PythonCode.importName(e.qualifiedName(), file), k -> new ArrayList<>()).add(e);
                }
            }
        }
        Set<String> seen = new TreeSet<>(); // two modules can import each other
        while (!byName.containsKey(name) && seen.add(name)) {
            String module = name.substring(0, name.length() - attribute.length() - 1);
            List<String> next = code.files(role -> role == FileRole.SOURCE).stream()
                    .filter(f -> PythonCode.importName(f).equals(module))
                    .flatMap(f -> code.imports(f).stream())
                    .map(i -> PythonCode.withoutSourceRoot(i.importedName()))
                    .filter(i -> i.endsWith("." + attribute)).distinct().toList();
            if (next.size() != 1) {
                return List.of();
            }
            name = next.get(0);
        }
        return byName.getOrDefault(name, List.of());
    }

    private void commands(List<EntryPointSummary> out) {
        for (String file : code.files(role -> role == FileRole.SOURCE)) {
            if (file.equals("__main__.py") || file.endsWith("/__main__.py")) {
                String name = file.equals("__main__.py") ? file
                        : "python -m " + PythonCode.importName(file.replace("/__main__.py", "/__init__.py"));
                out.add(new EntryPointSummary("file:" + file, name, "python", EntryPointCategory.MAIN,
                        "Python command (__main__.py)", file, List.of(new EvidenceRef("file:" + file, file)),
                        "High - Python runs this file for 'python -m'", "DISCOVERED"));
            }
        }
    }

    private void mainFunctions(List<EntryPointSummary> out, Set<String> declared) {
        for (Views.EntityView main : PythonCode.search(api, EntityKind.FUNCTION)) {
            String file = OnboardingText.fileOf(main);
            String module = main.qualifiedName().substring(0,
                    Math.max(0, main.qualifiedName().length() - ".main".length()));
            if (!main.name().equals("main") || FileRole.of(file) != FileRole.SOURCE
                    || declared.contains(main.stableId())) {
                continue;
            }
            Optional<Call> call = calls.stream().filter(c -> c.name().equals("main")
                    && c.fromId().equals("python:namespace:" + module)).findFirst();
            call.ifPresent(c -> out.add(new EntryPointSummary(main.stableId(),
                    PythonCode.importName(main.qualifiedName(), file), "python", EntryPointCategory.MAIN,
                    "Python main function (inferred)", main.location(),
                    List.of(OnboardingText.ref(main), new EvidenceRef(c.fromId(), c.location())),
                    "Medium - the file calls its own main() outside any function", "INFERRED")));
        }
    }

    /** One entry for each file and framework, at the first call. */
    private void webApps(List<EntryPointSummary> out) {
        Map<String, Call> first = new TreeMap<>();
        for (Call c : calls) {
            String file = OnboardingText.fileOf(c.location());
            String framework = WEB_APPS.get(c.name());
            if (framework != null && code.imports(file).stream().anyMatch(i ->
                    i.importedName().equals(framework) || i.importedName().startsWith(framework + "."))) {
                first.merge(file + " " + c.name(), c, (a, b) -> OnboardingText.lineOf(a.location()) <= OnboardingText.lineOf(b.location()) ? a : b);
            }
        }
        for (Call c : first.values()) {
            FileRole role = FileRole.of(OnboardingText.fileOf(c.location()));
            if (role == FileRole.SOURCE || role == FileRole.EXAMPLE) {
                out.add(new EntryPointSummary(c.fromId(), OnboardingText.fileOf(c.location()), "python",
                        EntryPointCategory.WEB_APP,
                        role == FileRole.EXAMPLE ? "Python web app in an example (inferred)"
                                : "Python web app (inferred)",
                        c.location(), List.of(new EvidenceRef(c.fromId(), c.location())),
                        "Medium - calls " + c.name() + "() and imports " + WEB_APPS.get(c.name()), "INFERRED"));
            }
        }
    }

    private void packageApis(List<EntryPointSummary> out) {
        for (String file : code.packages()) {
            String folder = file.substring(0, file.lastIndexOf('/'));
            String own = folder.replace('/', '.') + ".";
            String name = PythonCode.importName(file);
            List<Views.ImportView> exported = code.imports(file).stream().filter(i ->
                    i.importedName().startsWith(own) || i.importedName().startsWith(name + ".")).toList();
            if (!exported.isEmpty()) {
                out.add(new EntryPointSummary("file:" + file, "import " + name, "python",
                        EntryPointCategory.PACKAGE_API, "Python package API", file,
                        List.of(new EvidenceRef("file:" + file, exported.get(0).location())),
                        "High - the package file imports " + exported.size() + " name(s) from its own modules",
                        "DISCOVERED"));
            }
        }
    }

    private record Call(String fromId, String name, String location) {
    }
}
