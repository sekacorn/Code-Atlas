package com.codeatlas.ui;

import com.codeatlas.model.Entity;
import com.codeatlas.tools.AtlasToolApi;
import com.codeatlas.tools.FileRole;
import com.codeatlas.tools.NameUses;
import com.codeatlas.tools.Views;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static com.codeatlas.ui.Html.entityLink;
import static com.codeatlas.ui.Html.esc;
import static com.codeatlas.ui.Html.row;
import static com.codeatlas.ui.Html.urlEncode;

/**
 * The page of one class, function or other declaration. It answers first what can break when
 * someone changes it. Facts that Code Atlas can prove and links that it only supposes are in
 * different lists, and no use is in both, see {@link NameUses}.
 */
final class EntityPage {

    private static final int SHOWN = 8;
    private static final int SHOWN_USES = 4;
    private static final Set<String> LINKED_LANGUAGES = Set.of("python", "java", "ada");
    private static final Set<String> TYPES = Set.of("CLASS", "INTERFACE", "ENUM", "RECORD", "TYPE", "ANNOTATION",
            "PROTECTED_TYPE");
    private static final Set<String> WHOLE_FILES = Set.of("FILE", "NAMESPACE");

    private static final Map<String, String> LABELS = Map.ofEntries(
            Map.entry(Entity.Attributes.LINES_OF_CODE, "Lines"),
            Map.entry(Entity.Attributes.CYCLOMATIC_COMPLEXITY, "Complexity"),
            Map.entry(Entity.Attributes.VISIBILITY, "Visibility"),
            Map.entry(Entity.Attributes.EXTERNALLY_EXPOSED, "Code outside the scan can use it"),
            Map.entry(Entity.Attributes.PARAM_TYPES, "Types of the parameters"),
            Map.entry(Entity.Attributes.RETURN_TYPE_NORMALIZED, "Main type of the result"),
            Map.entry(Entity.Attributes.RETURN_TYPE, "Type of the result"),
            Map.entry(Entity.Attributes.FILE_HASH, "Checksum of the file"),
            Map.entry(Entity.Attributes.JPA_ENTITY, "Stored in a database"),
            Map.entry(Entity.Attributes.JPA_TABLE_NAME, "Database table"),
            Map.entry(Entity.Attributes.SPRING_DATA_REPOSITORY, "Spring Data repository"),
            Map.entry(Entity.Attributes.MANAGED_ENTITY_TYPE, "Loads and saves"),
            Map.entry(Entity.Attributes.DB_OBJECT_TYPE, "Type in the database"),
            Map.entry(Entity.Attributes.SQL_READS, "Tables that its SQL reads"),
            Map.entry(Entity.Attributes.SQL_WRITES, "Tables that its SQL changes"),
            Map.entry(Entity.Attributes.SQL_DYNAMIC, "Builds SQL while it runs"),
            Map.entry(Entity.Attributes.HTTP_METHOD, "Web method"),
            Map.entry(Entity.Attributes.HTTP_PATH, "Web address"),
            Map.entry(Entity.Attributes.HTTP_PARAMS, "Web parameters"),
            Map.entry(Entity.Attributes.ADA_PART, "Part of the Ada unit"),
            Map.entry(Entity.Attributes.NATIVE_METHOD, "Written in another language"));

    private final AtlasToolApi api;
    private final Views.EntityView entity;
    private final String id;
    private final String file;
    private final NameUses uses;

    EntityPage(AtlasToolApi api, Views.EntityView entity) {
        this.api = api;
        this.entity = entity;
        this.id = entity.stableId();
        this.file = Html.fileOf(entity.location());
        this.uses = api.getNameUses();
    }

    String body() {
        return "<h1>" + esc(entity.name()) + "</h1>" + whatItIs()
                + "<h2 id=\"used-by\">What can break if you change it</h2>" + usedBy()
                + whatItUses() + members() + details();
    }

    // ---- what it is ----

    private String whatItIs() {
        String line = Html.lineOf(entity.location());
        String kind = Html.word(entity.kind());
        StringBuilder b = new StringBuilder("<p>").append(esc(kind.substring(0, 1).toUpperCase(Locale.ROOT) + kind.substring(1)))
                .append(file.isEmpty() ? ". The scan has no file for it." : " in " + Html.fileLink(file, file)
                        + (line.isEmpty() ? "" : ", line " + line) + Html.role(file)).append("</p>");
        String full = api.shownName(entity);
        if (!full.equals(entity.name()) && !full.equals(file)) {
            b.append("<p>Full name: <code>").append(esc(full)).append("</code>");
            packageNames().stream().filter(n -> !n.equals(full)).limit(SHOWN_USES)
                    .forEach(n -> b.append(", also <code>").append(esc(n)).append("</code>"));
            b.append("</p>");
        }
        return b.append(LINKED_LANGUAGES.contains(entity.language()) && !file.isEmpty() ? "<p>"
                + Html.link(MapPage.fileUrl(file), "Show its file on the map") + "</p>" : "").toString();
    }

    private List<String> packageNames() {
        return uses.packageNamesOf(id).stream().map(NameUses.PackageName::name).distinct().toList();
    }

    // ---- what uses it ----

    private String usedBy() {
        NameUses.Uses users = uses.usersOf(id);
        StringBuilder b = new StringBuilder();
        if (users.proven().isEmpty()) {
            b.append(users.possible().isEmpty()
                    ? "<p>Code Atlas cannot tell. It found no use that it can prove, but other code can still use it.</p>"
                    : "<p>Code Atlas found possible uses, but it cannot prove them. They are below.</p>");
        } else {
            long files = files(users.proven());
            b.append("<p>Code Atlas can prove that ").append(FilePage.number(files, "file"))
                    .append(files == 1 ? " uses it.</p>" : " use it.</p>").append(groups(users.proven()));
        }
        b.append("<p class=\"meta\">").append(esc(whatTheListCanMiss(users.proven()))).append("</p>");
        if (!users.possible().isEmpty()) {
            b.append("<details").append(users.proven().isEmpty() ? " open" : "").append("><summary>Possible uses in ")
                    .append(FilePage.number(files(users.possible()), "file")).append("</summary><p>These places use the same ")
                    .append("name, or seem to use it. Code Atlas cannot prove that they mean this ")
                    .append(esc(Html.word(entity.kind()))).append(".</p>")
                    .append(groups(users.possible())).append("</details>");
        }
        return b.toString();
    }

    private static long files(List<NameUses.Use> all) {
        return all.stream().map(NameUses.Use::file).distinct().count();
    }

    private String whatTheListCanMiss(List<NameUses.Use> proven) {
        String line = "The list can miss " + switch (entity.language()) {
            case "python" -> "names in quotes, names that a file imports with *, calls on objects, and code outside this repository.";
            case "java" -> "types of local variables, types in angle brackets such as List<Item>, calls on objects, reflection, "
                    + "and code outside this repository.";
            case "ada" -> "calls to single procedures and functions, use through another unit, "
                    + "and code outside this repository.";
            default -> "uses that the scan does not record, and code outside this repository.";
        };
        if (!entity.language().equals("python") || WHOLE_FILES.contains(entity.kind())) {
            return line;
        }
        if (!uses.recordsFullPythonNames()) {
            return line + " It also misses uses through a package, because this scan cannot prove them. "
                    + "To find them, scan the repository again.";
        }
        List<String> names = packageNames();
        List<String> used = names.stream().filter(n -> proven.stream().anyMatch(u ->
                u.written().equals(n) || u.written().startsWith(n + "."))).toList();
        return names.isEmpty() ? line : line + (used.isEmpty()
                ? " Code Atlas can prove no use through the package, as " + names.get(0) + "."
                : " It includes uses through the package, as " + String.join(" and ", used) + ".");
    }

    /** One entry for each file, below source, tests, examples and documentation. */
    private String groups(List<NameUses.Use> all) {
        Map<String, Predicate<String>> roles = new LinkedHashMap<>();
        roles.put("Source", f -> !FileRole.isTest(f) && !FileRole.isExample(f) && !FileRole.isDocs(f));
        roles.put("Tests", FileRole::isTest);
        roles.put("Examples", FileRole::isExample);
        roles.put("Documentation", FileRole::isDocs);
        StringBuilder b = new StringBuilder();
        roles.forEach((title, role) -> {
            Map<String, List<NameUses.Use>> byFile = all.stream().filter(u -> role.test(u.file()))
                    .collect(Collectors.groupingBy(NameUses.Use::file, LinkedHashMap::new, Collectors.toList()));
            if (!byFile.isEmpty()) {
                b.append("<h3>").append(title).append(" (").append(FilePage.number(byFile.size(), "file")).append(")</h3>")
                        .append(FilePage.folded(List.copyOf(byFile.entrySet()), SHOWN, f -> file(f.getKey(), f.getValue()))
                                .replace("<ul class=\"plain\">", "<ul class=\"plain uses\">"));
            }
        });
        return b.toString();
    }

    private String file(String path, List<NameUses.Use> all) {
        Map<String, List<Integer>> places = new LinkedHashMap<>();
        all.forEach(u -> places.computeIfAbsent(user(u), k -> new ArrayList<>()).add(u.line()));
        List<String> lines = places.entrySet().stream().map(p -> p.getKey() + lines(p.getValue())).toList();
        return (path.isEmpty() ? "No file" : Html.fileLink(path, path)) + (path.equals(file) ? " (its own file)" : "")
                + inner(lines);
    }

    private static String inner(List<String> lines) {
        String first = lines.stream().limit(SHOWN_USES).map(l -> "<li>" + l + "</li>").collect(Collectors.joining());
        String rest = lines.stream().skip(SHOWN_USES).map(l -> "<li>" + l + "</li>").collect(Collectors.joining());
        return "<ul>" + first + "</ul>" + (rest.isEmpty() ? "" : "<details><summary>"
                + (lines.size() - SHOWN_USES) + " more in this file</summary><ul>" + rest + "</ul></details>");
    }

    /** One use as a sentence, for example "help_option creates it as click.Option". */
    private String user(NameUses.Use u) {
        boolean itself = u.used().stableId().equals(id);
        String it = itself ? "it" : entityLink(u.used().stableId(), shortName(u.used()));
        String passedOn = !u.kind().equals("IMPORTS") || !itself ? null : uses.packageNamesOf(id).stream()
                .filter(n -> n.file().equals(u.file()) && n.line() == u.line()).map(NameUses.PackageName::name)
                .findFirst().orElse(null);
        String verb = switch (u.kind()) {
            case "INHERITS" -> "is a subclass of " + it;
            case "SUBCLASS" -> "has a subclass of " + it;
            case "HINT" -> "names " + it + " in a type hint";
            case "CHECK" -> "checks for " + it + " with isinstance() or issubclass()";
            case "DECORATOR" -> "uses " + it + " as a decorator";
            case "REFERENCES" -> TYPES.contains(u.used().kind()) ? "has a field, parameter or result of the type "
                    + (itself ? esc(entity.name()) : it) : "names " + it;
            case "IMPORTS" -> passedOn != null ? "makes " + it + " available as <code>" + esc(passedOn) + "</code>"
                    : "imports " + it;
            default -> verb(u.kind(), TYPES.contains(u.used().kind())) + " " + it;
        };
        String written = passedOn != null || u.written().isEmpty() ? "" : " as <code>" + esc(u.written()) + "</code>";
        String subject = u.user().kind().equals("ENDPOINT") ? "The web address " + entityLink(u.user().stableId(), u.user().name())
                : WHOLE_FILES.contains(u.user().kind()) ? "The file" : entityLink(u.user().stableId(), shortName(u.user()));
        return subject + " " + verb + written;
    }

    private static String lines(List<Integer> all) {
        List<Integer> known = all.stream().filter(l -> l > 0).distinct().toList();
        return known.isEmpty() ? "" : (known.size() == 1 ? " (line " : " (lines ") + known.stream().limit(SHOWN)
                .map(String::valueOf).collect(Collectors.joining(", ")) + (known.size() > SHOWN
                        ? " and " + (known.size() - SHOWN) + " more" : "") + ")";
    }

    private static String verb(String kind, boolean type) {
        return switch (kind) {
            case "IMPORTS" -> "imports";
            case "INHERITS", "SUBCLASS" -> "extends";
            case "IMPLEMENTS" -> "implements";
            case "INSTANTIATES" -> "creates";
            case "CALLS", "INVOKES" -> type ? "creates" : "calls";
            case "HINT" -> "names in a type hint";
            case "CHECK" -> "checks for";
            case "DECORATOR" -> "uses as a decorator";
            case "REFERENCES" -> type ? "has the type" : "names";
            case "NAME" -> "names";
            case "READS_FROM" -> "reads";
            case "WRITES_TO" -> "changes";
            case "MAPS_TO" -> "is stored in";
            case "PERSISTS_TO" -> "saves to";
            case "MANAGES" -> "loads and saves";
            case "CONSUMES" -> "takes";
            case "PRODUCES" -> "gives back";
            case "VALIDATED_BY" -> "is checked by";
            case "CONFIGURES" -> "has settings for";
            case "DEPENDS_ON" -> "depends on";
            case "DECLARES_MAIN" -> "starts";
            default -> "uses";
        };
    }

    /** The name with the class around it, such as {@code Option.get_help}, because many methods have one name. */
    private String shortName(Views.EntityView e) {
        String full = api.shownName(e);
        int parameters = full.indexOf('(');
        String name = parameters < 0 ? full : full.substring(0, parameters);
        if (!Set.of("METHOD", "CONSTRUCTOR", "FIELD").contains(e.kind())) {
            return e.name();
        }
        int own = Math.max(name.lastIndexOf('.'), name.lastIndexOf('#'));
        return name.substring(name.lastIndexOf('.', own - 1) + 1).replace('#', '.')
                + (parameters < 0 ? "" : full.substring(parameters));
    }

    // ---- what it uses ----

    private String whatItUses() {
        NameUses.Uses used = uses.usedBy(id);
        if (used.proven().isEmpty() && used.possible().isEmpty()) {
            return "";
        }
        return "<h2 id=\"uses\">What it uses</h2>" + (used.proven().isEmpty()
                ? "<p>Code Atlas can prove no use of other code in this repository.</p>" : targets(used.proven()))
                + (used.possible().isEmpty() ? "" : "<details><summary>Possible uses of "
                        + FilePage.number(used.possible().stream().map(u -> u.used().stableId()).distinct().count(), "other name")
                        + "</summary><p>The code uses these names, but Code Atlas cannot prove that it means these "
                        + "declarations. Names with more than " + NameUses.MOST_CANDIDATES + " declarations are not here.</p>"
                        + targets(used.possible()) + "</details>");
    }

    private String targets(List<NameUses.Use> all) {
        Map<String, List<NameUses.Use>> byTarget = all.stream().collect(Collectors.groupingBy(u -> u.used().stableId(),
                LinkedHashMap::new, Collectors.toList()));
        return FilePage.folded(List.copyOf(byTarget.values()), SHOWN, uses -> {
            NameUses.Use first = uses.get(0);
            String how = uses.stream().map(u -> verb(u.kind(), TYPES.contains(u.used().kind())))
                    .distinct().collect(Collectors.joining(", "));
            return esc(how.substring(0, 1).toUpperCase(Locale.ROOT) + how.substring(1)) + " "
                    + entityLink(first.used().stableId(), shortName(first.used())) + " <span class=\"meta\">"
                    + esc(Html.word(first.used().kind())) + (Html.fileOf(first.used().location()).isEmpty() ? ""
                            : " in " + esc(Html.fileOf(first.used().location()))) + "</span>";
        });
    }

    // ---- members ----

    private String members() {
        List<AtlasToolApi.Member> all = api.getMemberList(id);
        if (all.isEmpty()) {
            return "";
        }
        List<AtlasToolApi.Member> open = all.stream().filter(AtlasToolApi.Member::isPublic).toList();
        List<AtlasToolApi.Member> hidden = all.stream().filter(m -> !m.isPublic()).toList();
        Function<AtlasToolApi.Member, String> item = m -> {
            Views.EntityView e = m.entity();
            String name = e.qualifiedName();
            String line = Html.lineOf(e.location());
            return entityLink(e.stableId(), e.name() + (name.indexOf('(') < 0 ? "" : name.substring(name.indexOf('('))))
                    + " <span class=\"meta\">" + esc(Html.word(e.kind())) + (line.isEmpty() ? "" : ", line " + line) + "</span>";
        };
        return "<h2 id=\"members\">Its members</h2>" + (open.isEmpty() ? "<p>It has no public members.</p>"
                : FilePage.folded(open, SHOWN, item)) + (hidden.isEmpty() ? "" : "<details><summary>"
                + FilePage.number(hidden.size(), "private member") + "</summary><ul class=\"plain\">" + hidden.stream()
                        .map(m -> "<li>" + item.apply(m) + "</li>").collect(Collectors.joining()) + "</ul></details>");
    }

    // ---- technical details ----

    private String details() {
        StringBuilder b = new StringBuilder("<details class=\"more\"><summary>Technical details</summary><table>");
        b.append(row("Language", esc(entity.language())));
        entity.attributes().forEach((key, value) -> b.append(row(label(key), esc(value.equals("true") ? "yes"
                : value.equals("false") ? "no" : value))));
        b.append(row("Name in the index", esc(entity.qualifiedName())))
                .append(row("Stable id", "<span class=\"loc\">" + esc(id) + "</span>"))
                .append(row("Build module", buildModule())).append("</table><p>Data lineage: ")
                .append(Html.link("/lineage?id=" + urlEncode(id) + "&dir=upstream", "where its data comes from")).append(" · ")
                .append(Html.link("/lineage?id=" + urlEncode(id) + "&dir=downstream", "where its data goes to"));
        return b.append("</p></details>").toString();
    }

    private String buildModule() {
        List<Views.NeighborView> modules = api.getBuildMembership(id).value();
        if (!modules.isEmpty()) {
            return modules.stream().map(m -> entityLink(m.entity().stableId(), m.entity().name()))
                    .collect(Collectors.joining(", "));
        }
        List<String> projects = new ArrayList<>(api.getPythonProjectFiles());
        projects.removeIf(p -> !file.startsWith(p.substring(0, p.length() - FilePage.name(p).length())));
        // The nearest project file is the one that describes this code.
        return entity.language().equals("python") && !projects.isEmpty()
                ? "None. " + Html.fileLink(projects.get(projects.size() - 1), projects.get(projects.size() - 1))
                        + " describes the project, but names no modules."
                : "The scan found no build module for it.";
    }

    /** A plain label. An unknown name such as "fieldType" becomes "Field type". */
    private static String label(String key) {
        String words = key.replaceAll("([a-z])([A-Z])", "$1 $2").toLowerCase(Locale.ROOT);
        return LABELS.getOrDefault(key, words.isEmpty() ? key : words.substring(0, 1).toUpperCase(Locale.ROOT) + words.substring(1));
    }
}
