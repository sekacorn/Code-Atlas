package com.codeatlas.parser.ada;

import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.EvidenceKeys;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.model.SourceLocation;
import com.codeatlas.parser.api.ParseRequest;
import com.codeatlas.parser.api.ParseResult;
import com.codeatlas.parser.api.RepositoryParser;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A deterministic, dependency-free scanner for Ada and SPARK sources.
 *
 * <p>There is no mature offline Ada grammar for the JVM, so rather than pull in a
 * native toolchain (which would break the "no admin, fully offline" requirement)
 * {@link AdaStructure} first finds where each unit starts and ends, and this parser
 * then reads the text of each unit line by line. It extracts the structure the platform needs &mdash;
 * packages, subprograms, types, {@code with} dependencies, SPARK contracts,
 * renamings, generic instantiations and exceptions &mdash; each anchored to a line
 * so findings stay traceable.
 *
 * <p>It is intentionally conservative: cross-unit call targets are emitted as
 * unresolved edges for the core Linker, and anything it cannot confidently
 * classify is simply skipped rather than guessed.
 */
public final class AdaLanguageParser implements RepositoryParser {

    static final String LANGUAGE = "ada";

    // Case-insensitive: Ada is not case sensitive.
    private static final int CI = Pattern.CASE_INSENSITIVE;
    private static final Pattern TYPE = Pattern.compile("^\\s*(sub)?type\\s+(\\w+)\\s+is\\s+(.*)", CI);
    private static final Pattern EXCEPTION = Pattern.compile("^\\s*(\\w+)\\s*:\\s*exception\\s*;", CI);
    private static final Pattern PRE_START = Pattern.compile("\\bPre\\s*=>\\s*+", CI);
    private static final Pattern PRE_CONDITION = Pattern.compile("(.+?)(?:,\\s*(?:Post|Global|Depends|Contract_Cases)\\b|;|$)", CI);
    private static final Pattern POST_START = Pattern.compile("\\bPost\\s*=>\\s*+", CI);
    private static final Pattern POST_CONDITION = Pattern.compile("(.+?)(?:,\\s*(?:Pre|Global|Depends|Contract_Cases)\\b|;|$)", CI);
    private static final Pattern LINE_BREAK = Pattern.compile("[\\n\\r\\x{85}\\x{2028}\\x{2029}]");
    private static final Pattern SPACE_AT_END = Pattern.compile("[ \\t\\x0B\\f]$");
    /** A name, and group 2 if it is a call. It matches each name as a whole, so no part is read again. */
    private static final Pattern CALL =
            Pattern.compile("\\b([A-Za-z]\\w*+(?:\\.[A-Za-z]\\w*+)*+)(\\s*+\\()?+");
    // A statement that is just an identifier and a semicolon is a parameterless call.
    private static final Pattern BARE_CALL = Pattern.compile("^\\s*([A-Za-z]\\w*(?:\\.[A-Za-z]\\w*)*)\\s*;\\s*$");
    // Object declaration: "Name, Name2 : [constant] Type ..." (package state or subprogram local).
    private static final Pattern VARIABLE_DECL =
            Pattern.compile("^\\s*(\\w+(?:\\s*,\\s*\\w+)*)\\s*:\\s*(constant\\s+)?([\\w.]+)", CI);
    // Assignment statement: "Target :=" (whole-object or dotted component).
    private static final Pattern ASSIGNMENT = Pattern.compile("^\\s*([\\w.]+)\\s*:=");
    // Dotted identifier not followed by '(' — a qualified reference, not a call.
    private static final Pattern QUALIFIED_REF =
            Pattern.compile("\\b([A-Za-z]\\w*(?:\\.[A-Za-z]\\w*)+)\\b(?!\\s*\\()");

    static final Set<String> KEYWORDS = Set.of(
            "abort", "abs", "abstract", "accept", "access", "aliased", "all", "and", "array", "at",
            "begin", "body", "case", "constant", "declare", "delay", "delta", "digits", "do", "else",
            "elsif", "end", "entry", "exception", "exit", "for", "function", "generic", "goto", "if",
            "in", "interface", "is", "limited", "loop", "mod", "new", "not", "null", "of", "or",
            "others", "out", "overriding", "package", "pragma", "private", "procedure", "protected",
            "raise", "range", "record", "rem", "renames", "requeue", "return", "reverse", "select",
            "separate", "some", "subtype", "synchronized", "tagged", "task", "terminate", "then",
            "type", "until", "use", "when", "while", "with", "xor");

    @Override
    public String languageId() {
        return LANGUAGE;
    }

    @Override
    public String displayName() {
        return "Ada / SPARK";
    }

    @Override
    public String parserVersion() {
        // 1.1.0: package-state variables, state read/write candidates, qualified
        // call names, call locations, parameter/return type attributes.
        // 1.2.0: Windows line ends.
        // 1.3.0: start, end and parent of units from the whole file and not from single lines,
        // use clauses, and the new name in a renaming.
        // 1.3.1: the language of the computer has no effect.
        // 1.4.0: calls of a procedure in another package that has the same name as the caller.
        return "1.4.0";
    }

    @Override
    public boolean supports(ParseRequest request) {
        String ext = request.extension();
        return ext.equals("ads") || ext.equals("adb") || ext.equals("ada");
    }

    @Override
    public ParseResult parse(ParseRequest request) {
        ParseResult.Builder out = ParseResult.builder(LANGUAGE, request.relativePath());
        String file = request.relativePath();
        boolean isBody = request.extension().equals("adb");

        Entity fileEntity = Entity.builder(EntityKind.FILE, fileName(file))
                .qualifiedName(file).language(LANGUAGE)
                .location(SourceLocation.ofFile(file))
                .attribute(Entity.Attributes.FILE_HASH, request.contentHash())
                .build();
        out.entity(fileEntity);

        // Windows and Linux line ends must give the same positions and the same facts.
        new Reader(out, fileEntity, request.content().replace("\r\n", "\n"), isBody).read();
        return out.build();
    }

    /** Reads one file: the units from {@link AdaStructure}, and the lines inside them. */
    private final class Reader {

        private final ParseResult.Builder out;
        private final Entity fileEntity;
        private final String file;
        private final String text;
        private final boolean isBody;
        private final int lines;
        private final AdaStructure structure;
        private final Deque<Scope> scopes = new ArrayDeque<>();
        // Package-level state declared in THIS file (lower-cased simple name -> entity),
        // used to detect same-file reads/writes of package state.
        private final Map<String, Entity> fileState = new LinkedHashMap<>();
        /** The subprograms that this file declares, to find the expression function that completes one. */
        private final Set<String> declared = new HashSet<>();

        Reader(ParseResult.Builder out, Entity fileEntity, String text, boolean isBody) {
            this.out = out;
            this.fileEntity = fileEntity;
            this.file = fileEntity.qualifiedName();
            this.text = text;
            this.isBody = isBody;
            this.lines = (int) text.chars().filter(c -> c == '\n').count() + 1;
            this.structure = AdaStructure.of(text, lines);
        }

        void read() {
            for (AdaStructure.WithClause with : structure.withClauses()) {
                out.relationship(Relationship.builder(RelationshipKind.IMPORTS, fileEntity.id(), with.name())
                        .resolved(false).attribute("typeName", with.name())
                        .location(new SourceLocation(file, with.line(), with.line(), 0, 0)).build());
            }
            List<Event> events = events();
            int event = 0;
            int hidden = 0;
            int lineStart = 0;
            for (int lineNo = 1; lineNo <= lines; lineNo++) {
                int newLine = text.indexOf('\n', lineStart);
                int lineEnd = newLine < 0 ? text.length() : newLine;
                String line = AdaLexUtil.strip(text.substring(lineStart, lineEnd));
                int from = 0;
                while (event < events.size() && events.get(event).position() <= lineEnd) {
                    Event e = events.get(event++);
                    int to = Math.max(from, e.position() - lineStart);
                    readPart(line, from, to, hidden, lineStart, lineNo);
                    from = to;
                    hidden += e.hide();
                    if (e.unit() != null) {
                        change(e);
                    } else if (e.use() != null) {
                        use(e.use());
                    }
                }
                readPart(line, from, line.length(), hidden, lineStart, lineNo);
                lineStart = lineEnd + 1;
            }
        }

        /** What happens at one position of the text. */
        private record Event(int position, int hide, AdaStructure.Unit unit, boolean opens,
                             AdaStructure.UseClause use) {
        }

        private List<Event> events() {
            List<Event> events = new ArrayList<>();
            for (AdaStructure.Range range : structure.hidden()) {
                events.add(new Event(range.start(), 1, null, false, null));
                events.add(new Event(range.end(), -1, null, false, null));
            }
            List<AdaStructure.Unit> units = structure.units();
            // Units that end at the same position end from the inside to the outside.
            for (int i = units.size() - 1; i >= 0; i--) {
                if (units.get(i).hasContent()) {
                    events.add(new Event(units.get(i).end, 0, units.get(i), false, null));
                }
            }
            units.forEach(u -> events.add(new Event(u.start, 0, u, true, null)));
            structure.useClauses().forEach(u -> events.add(new Event(u.position(), 0, null, false, u)));
            events.sort(Comparator.comparingInt(Event::position));
            return events;
        }

        /** The linker keeps this only when the package is in the repository. */
        private void use(AdaStructure.UseClause use) {
            out.relationship(Relationship.builder(RelationshipKind.IMPORTS,
                            scopes.isEmpty() ? fileEntity.id() : scopes.peek().id, use.name())
                    .resolved(false).attribute(EvidenceKeys.TYPE_NAME, use.name())
                    .attribute(EvidenceKeys.CLAUSE, "use").location(at(use.line())).build());
        }

        private SourceLocation at(int line) {
            return new SourceLocation(file, line, line, 0, 0);
        }

        private void change(Event e) {
            AdaStructure.Unit unit = e.unit();
            if (!e.opens()) {
                finalizeScope(out, scopes.pop(), file, unit.endLine);
            } else if (!unit.name.isEmpty()) {
                open(unit);
            } else if (unit.hasContent()) {
                // A file with errors. The scope keeps the later ends in step.
                scopes.push(scopes.isEmpty() ? new Scope(null, "", "", fileEntity.id(), unit)
                        : new Scope(null, "", scopes.peek().qualifiedName, scopes.peek().id, unit));
            }
        }

        private void open(AdaStructure.Unit unit) {
            if (unit.form == AdaStructure.Form.RENAMING) {
                if (!unit.target.isEmpty()) {
                    out.relationship(Relationship.builder(RelationshipKind.RENAMES,
                                    scopes.isEmpty() ? fileEntity.id() : scopes.peek().id, unit.target)
                            .resolved(false).attribute(EvidenceKeys.TYPE_NAME, unit.target)
                            .attribute(EvidenceKeys.LOCAL_NAME, unit.name).location(at(unit.startLine)).build());
                }
                if (!unit.isSubprogram()) {
                    return;
                }
            }
            if (unit.form == AdaStructure.Form.INSTANCE) {
                Entity e = emitLeaf(out, scopes, fileEntity, unit.kind, unit.name, file, unit.startLine);
                out.relationship(Relationship.builder(RelationshipKind.INSTANTIATES, e.id(), unit.target)
                        .resolved(false).attribute("typeName", unit.target).location(at(unit.startLine)).build());
            } else if (unit.isSubprogram()) {
                openSubprogram(unit);
            } else {
                openContainer(unit);
            }
        }

        /** A package, a task or a protected object. */
        private void openContainer(AdaStructure.Unit unit) {
            Scope parent = scopes.peek();
            String prefix = parent != null ? parent.qualifiedName : unit.separateFrom;
            String qn = prefix != null ? prefix + "." + unit.name : unit.name;
            // Identity is location-independent: a package spec and body share one id.
            String id = Entity.stableId(LANGUAGE, unit.kind, qn);
            out.relationship(Relationship.builder(RelationshipKind.CONTAINS,
                    parent != null ? parent.id : fileEntity.id(), id).build());
            if (unit.form == AdaStructure.Form.STUB) {
                return; // the body is in a file of its own
            }
            Scope scope = new Scope(unit.kind, unit.name, qn, id, unit);
            boolean body = unit.isBody || unit.kind == EntityKind.PACKAGE && isBody;
            scope.adaPart = body ? "body" : "spec";
            if (unit.hasContent()) {
                scopes.push(scope);
            } else {
                finalizeScope(out, scope, file, unit.startLine);
            }
        }

        private void openSubprogram(AdaStructure.Unit unit) {
            Scope parent = scopes.peek();
            int dot = unit.name.startsWith("\"") ? -1 : unit.name.lastIndexOf('.');
            String name = unit.name.substring(dot + 1);
            String prefix = parent != null ? parent.qualifiedName + "."
                    : unit.separateFrom != null ? unit.separateFrom + "." : "";
            // The normalized parameter profile is part of the identity so overloads stay
            // distinct while a spec and its body (identical profile) share one identity.
            String decl = declaration(unit.start, unit.headerEnd);
            String profile = signatureProfile(decl);
            String qn = prefix + unit.name + profile;
            SourceLocation loc = new SourceLocation(file, unit.startLine, unit.startLine, 0, 0);
            String id = Entity.stableId(LANGUAGE, unit.kind, qn);
            out.relationship(Relationship.builder(RelationshipKind.CONTAINS,
                    parent != null ? parent.id : fileEntity.id(), id).build());
            if (unit.form == AdaStructure.Form.STUB) {
                return; // the body is in a file of its own
            }

            Scope scope = new Scope(unit.kind, name, qn, id, unit);
            scope.paramTypes = profile.isEmpty() ? null : profile.substring(1, profile.length() - 1);
            scope.returnType = unit.kind == EntityKind.FUNCTION ? returnTypeOf(decl) : null;
            // An aspect comes before "is", or after the expression of an expression function.
            Contracts contracts = contractsFrom(unit.form == AdaStructure.Form.EXPRESSION
                    ? declaration(unit.start, unit.end) : decl);
            scope.pre = contracts.pre();
            scope.post = contracts.post();
            scope.locals.addAll(paramNamesOf(decl));
            boolean visible = parent == null || !parent.isSubprogram();
            boolean first = declared.add(id);
            if (unit.hasContent() || unit.form == AdaStructure.Form.NULL_PROCEDURE) {
                // A subprogram defined in a package body (no matching spec seen) is a
                // body-local helper: not externally exposed, so uncalled ones can surface.
                scope.exposed = !isBody && visible;
                scope.adaPart = isBody || !first ? "body" : "spec";
                if (unit.hasContent()) {
                    scopes.push(scope);
                } else {
                    finalizeScope(out, scope, file, unit.endLine);
                }
                return;
            }
            // Spec / declaration: build immediately, with any SPARK contracts attached.
            Entity.Builder b = Entity.builder(unit.kind, name).id(id).qualifiedName(qn).language(LANGUAGE)
                    .location(loc)
                    .attribute(Entity.Attributes.EXTERNALLY_EXPOSED, visible);
            if (scope.paramTypes != null) {
                b.attribute(Entity.Attributes.PARAM_TYPES, scope.paramTypes);
            }
            if (scope.returnType != null) {
                b.attribute(Entity.Attributes.RETURN_TYPE, scope.returnType);
            }
            applyPart(b, "spec", loc);
            applyContracts(b, contracts);
            out.entity(b.build());
        }

        /** This part of the text as one line, without comments, strings and the last {@code is} or semicolon. */
        private String declaration(int start, int end) {
            StringBuilder all = new StringBuilder();
            text.substring(start, end).lines().forEach(l -> all.append(AdaLexUtil.strip(l)).append(' '));
            String joined = all.toString().stripTrailing();
            return joined.endsWith(";") ? joined.substring(0, joined.length() - 1)
                    : joined.length() >= 2 && isWordAt(joined, joined.length() - 2, "is")
                    ? joined.substring(0, joined.length() - 2) : joined;
        }

        private void readPart(String line, int from, int to, int hidden, int lineStart, int lineNo) {
            // Comments are cut off, so the line can be shorter than its text.
            int end = Math.min(to, line.length());
            if (hidden == 0 && from < end) {
                String part = line.substring(from, end);
                if (!part.isBlank()) {
                    Scope top = scopes.peek();
                    if (top != null) {
                        top.inBody = lineStart + from >= top.unit.begin;
                    }
                    readStatement(part, from == 0 && structure.startsInParentheses(lineNo), lineNo);
                }
            }
        }

        private void readStatement(String line, boolean inParentheses, int lineNo) {
            Matcher m;
            if ((m = TYPE.matcher(line)).find()) {
                emitType(out, scopes, fileEntity, m.group(2), m.group(3), file, lineNo, !isBody);
                return;
            }
            if ((m = EXCEPTION.matcher(line)).find()) {
                emitLeaf(out, scopes, fileEntity, EntityKind.EXCEPTION, m.group(1), file, lineNo);
                return;
            }

            // Object declarations: package-level state variables vs subprogram locals.
            // The line still falls through so initializer calls are extracted below.
            boolean declLine = false;
            Scope top = scopes.peek();
            Matcher vd = VARIABLE_DECL.matcher(line);
            if (!inParentheses && vd.find() && isDeclarableType(vd.group(3)) && top != null && !top.inBody) {
                declLine = true;
                if (top.kind == EntityKind.PACKAGE) {
                    boolean constant = vd.group(2) != null;
                    for (String name : vd.group(1).split(",")) {
                        Entity var = emitStateVariable(out, top, name.trim(), vd.group(3),
                                constant, !isBody, file, lineNo);
                        fileState.put(var.name().toLowerCase(Locale.ROOT), var);
                    }
                } else if (top.isSubprogram()) {
                    for (String name : vd.group(1).split(",")) {
                        top.locals.add(name.trim().toLowerCase(Locale.ROOT));
                    }
                }
            }

            // Reads and writes of package state (statements in a subprogram body or
            // a package elaboration part).
            if (!declLine && top != null && top.inBody) {
                String readRegion = line;
                Matcher asg = ASSIGNMENT.matcher(line);
                if (asg.find()) {
                    emitStateWrite(out, scopes, asg.group(1), file, lineNo);
                    readRegion = line.substring(asg.end());
                }
                emitStateReads(out, scopes, fileState, readRegion, file, lineNo);
            }
            extractCalls(out, scopes, line, file, lineNo);
        }
    }

    // ---- scope handling ----

    /** A package or subprogram whose full extent is only known at its {@code end}. */
    private static final class Scope {
        final EntityKind kind;
        final String simpleName;
        final String qualifiedName;
        final String id;
        final AdaStructure.Unit unit;
        boolean exposed = true; // packages are visible; body-local subprograms are not
        String adaPart = "spec"; // spec | body — which unit this declaration came from
        String pre;
        String post;
        String paramTypes;  // normalized profile without parentheses, e.g. "Integer,Float"
        String returnType;  // functions only
        boolean inBody;     // true after the `begin` of the unit
        final Set<String> locals = new HashSet<>();       // lower-cased local names + parameters
        final Set<String> touchedState = new HashSet<>(); // dedupe of state read/write emissions

        Scope(EntityKind kind, String simpleName, String qualifiedName, String id, AdaStructure.Unit unit) {
            this.kind = kind;
            this.simpleName = simpleName;
            this.qualifiedName = qualifiedName;
            this.id = id;
            this.unit = unit;
        }

        boolean isSubprogram() {
            return kind == EntityKind.PROCEDURE || kind == EntityKind.FUNCTION;
        }
    }

    /**
     * Records which Ada unit a declaration came from (spec/body) plus its location,
     * so a spec-only or body-only entity honestly reports its evidence even before
     * (or without) a merge, and merges simply OR the flags together.
     */
    private static void applyPart(Entity.Builder b, String part, SourceLocation loc) {
        b.attribute(Entity.Attributes.ADA_PART, part);
        if ("spec".equals(part)) {
            b.attribute(Entity.Attributes.HAS_SPEC, true);
            b.attribute(Entity.Attributes.HAS_BODY, false);
            b.attribute(Entity.Attributes.SPEC_LOCATION, loc.toString());
        } else {
            b.attribute(Entity.Attributes.HAS_BODY, true);
            b.attribute(Entity.Attributes.HAS_SPEC, false);
            b.attribute(Entity.Attributes.BODY_LOCATION, loc.toString());
        }
    }

    private static void applyContracts(Entity.Builder b, Contracts c) {
        if (c.pre() != null) {
            b.attribute("sparkPrecondition", c.pre().trim());
            b.attribute(Entity.Attributes.LANGUAGE_FEATURE, "spark-contract");
        }
        if (c.post() != null) {
            b.attribute("sparkPostcondition", c.post().trim());
            b.attribute(Entity.Attributes.LANGUAGE_FEATURE, "spark-contract");
        }
    }

    private void emitType(ParseResult.Builder out, Deque<Scope> scopes, Entity file,
                          String name, String definition, String path, int lineNo, boolean exposed) {
        String feature = classifyType(definition);
        Scope parent = scopes.peek();
        String qn = (parent != null ? parent.qualifiedName + "." : "") + name;
        SourceLocation loc = new SourceLocation(path, lineNo, lineNo, 0, 0);
        Entity e = Entity.builder(EntityKind.TYPE, name).qualifiedName(qn).language(LANGUAGE)
                .location(loc).attribute(Entity.Attributes.LANGUAGE_FEATURE, feature)
                .attribute(Entity.Attributes.EXTERNALLY_EXPOSED, exposed).build();
        out.entity(e);
        out.relationship(Relationship.builder(RelationshipKind.CONTAINS,
                parent != null ? parent.id : file.id(), e.id()).build());
    }

    private Entity emitLeaf(ParseResult.Builder out, Deque<Scope> scopes, Entity file,
                            EntityKind kind, String name, String path, int lineNo) {
        Scope parent = scopes.peek();
        String qn = (parent != null ? parent.qualifiedName + "." : "") + name;
        SourceLocation loc = new SourceLocation(path, lineNo, lineNo, 0, 0);
        Entity e = Entity.builder(kind, name).qualifiedName(qn).language(LANGUAGE).location(loc).build();
        out.entity(e);
        out.relationship(Relationship.builder(RelationshipKind.CONTAINS,
                parent != null ? parent.id : file.id(), e.id()).build());
        return e;
    }

    private void finalizeScope(ParseResult.Builder out, Scope scope, String path, int endLine) {
        if (scope.kind == null) {
            return;
        }
        SourceLocation loc = new SourceLocation(path, scope.unit.startLine, endLine, 0, 0);
        Entity.Builder b = Entity.builder(scope.kind, scope.simpleName).id(scope.id)
                .qualifiedName(scope.qualifiedName).language(LANGUAGE).location(loc)
                .attribute(Entity.Attributes.LINES_OF_CODE, loc.lineSpan())
                .attribute(Entity.Attributes.EXTERNALLY_EXPOSED, scope.exposed);
        applyPart(b, scope.adaPart, loc);
        if (scope.isSubprogram()) {
            if ("spec".equals(scope.adaPart)) { // an expression function without an earlier declaration
                b.attribute(Entity.Attributes.HAS_BODY, true);
                b.attribute(Entity.Attributes.BODY_LOCATION, loc.toString());
            }
            b.attribute(Entity.Attributes.CYCLOMATIC_COMPLEXITY, scope.unit.complexity);
            if (scope.paramTypes != null) {
                b.attribute(Entity.Attributes.PARAM_TYPES, scope.paramTypes);
            }
            if (scope.returnType != null) {
                b.attribute(Entity.Attributes.RETURN_TYPE, scope.returnType);
            }
        }
        if (scope.pre != null) {
            b.attribute("sparkPrecondition", scope.pre.trim());
            b.attribute(Entity.Attributes.LANGUAGE_FEATURE, "spark-contract");
        }
        if (scope.post != null) {
            b.attribute("sparkPostcondition", scope.post.trim());
            b.attribute(Entity.Attributes.LANGUAGE_FEATURE, "spark-contract");
        }
        out.entity(b.build());
    }

    // ---- detail extraction ----

    /** SPARK pre/postconditions extracted from a subprogram's aspect list. */
    private record Contracts(String pre, String post) {
    }

    /** The SPARK Pre and Post conditions in a declaration. */
    private static Contracts contractsFrom(String declaration) {
        return new Contracts(condition(PRE_START, PRE_CONDITION, declaration),
                condition(POST_START, POST_CONDITION, declaration));
    }

    /** The first condition that has an end, or null. A condition does not go past the end of its line. */
    private static String condition(Pattern start, Pattern condition, String text) {
        Matcher from = start.matcher(text);
        Matcher lineBreak = LINE_BREAK.matcher(text);
        int withoutEnd = 0; // a condition that starts before this position has no end
        while (from.find()) {
            if (from.end() < withoutEnd) {
                continue;
            }
            Matcher m = condition.matcher(text).region(from.end(), text.length());
            // The second check finds an empty condition: a space, and then directly the end.
            if (m.lookingAt() || " \t\f\u000B".indexOf(text.charAt(from.end() - 1)) >= 0
                    && m.region(from.end() - 1, text.length()).lookingAt()) {
                return m.group(1);
            }
            if (from.end() == text.length() && SPACE_AT_END.matcher(text).find(from.start())) {
                return "";
            }
            withoutEnd = lineBreak.find(from.end()) ? lineBreak.start() : text.length();
        }
        return null;
    }

    private static final Set<String> PARAM_MODES = Set.of("in", "out", "aliased", "constant");

    /**
     * Extracts a normalized parameter profile such as {@code (Integer)} or
     * {@code (Integer,Float)} from a subprogram declaration, or {@code ""} when it
     * has no parameters. This is what distinguishes overloaded subprograms while
     * keeping a specification and its body (identical profiles) as one identity.
     *
     * <p>Types are normalized to their source spelling with modes ({@code in},
     * {@code out}, {@code aliased}, {@code constant}) and defaults stripped and
     * whitespace collapsed. Full type resolution is out of scope (see
     * KNOWN_LIMITATIONS.md), so the profile is deterministic but not fully qualified.
     */
    private static String signatureProfile(String decl) {
        String params = parenRegion(decl);
        return params == null ? "" : normalizeProfile(params);
    }

    /** Lower-cased parameter names of a declaration ({@code A, B : Integer; C : Float}). */
    private static Set<String> paramNamesOf(String decl) {
        String params = parenRegion(decl);
        Set<String> names = new HashSet<>();
        if (params == null) {
            return names;
        }
        int depth = 0;
        int start = 0;
        for (int i = 0; i <= params.length(); i++) {
            char c = i < params.length() ? params.charAt(i) : ';';
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            }
            if (depth == 0 && (c == ';' || i == params.length())) {
                String one = params.substring(start, i);
                start = i + 1;
                int colon = one.indexOf(':');
                if (colon > 0) {
                    for (String n : one.substring(0, colon).split(",")) {
                        if (!n.isBlank()) {
                            names.add(n.trim().toLowerCase(Locale.ROOT));
                        }
                    }
                }
            }
        }
        return names;
    }

    /** The declared return type of a function declaration, or {@code null}. */
    private static String returnTypeOf(String decl) {
        Matcher m = Pattern.compile("\\breturn\\s+([\\w.]+)", CI).matcher(decl);
        return m.find() ? m.group(1) : null;
    }

    /** The text inside the declaration's top-level parentheses, or {@code null}. */
    private static String parenRegion(String decl) {
        int open = decl.indexOf('(');
        if (open < 0) {
            return null;
        }
        int depth = 0;
        for (int p = open; p < decl.length(); p++) {
            char c = decl.charAt(p);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                if (--depth == 0) {
                    return decl.substring(open + 1, p);
                }
            }
        }
        return null;
    }

    private static boolean isWordAt(String s, int i, String word) {
        if (!s.regionMatches(true, i, word, 0, word.length())) {
            return false;
        }
        boolean beforeOk = i == 0 || !Character.isLetterOrDigit(s.charAt(i - 1));
        int after = i + word.length();
        boolean afterOk = after >= s.length() || !Character.isLetterOrDigit(s.charAt(after));
        return beforeOk && afterOk;
    }

    private static String normalizeProfile(String params) {
        if (params.isBlank()) {
            return "";
        }
        StringBuilder profile = new StringBuilder("(");
        boolean first = true;
        int depth = 0;
        int start = 0;
        // Split parameter declarations on top-level ';'.
        for (int i = 0; i <= params.length(); i++) {
            char c = i < params.length() ? params.charAt(i) : ';';
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            }
            if (depth == 0 && (c == ';' || i == params.length())) {
                String decl = params.substring(start, i);
                start = i + 1;
                int colon = decl.indexOf(':');
                if (colon < 0) {
                    continue;
                }
                int names = 1;
                for (char nc : decl.substring(0, colon).toCharArray()) {
                    if (nc == ',') {
                        names++;
                    }
                }
                String type = cleanType(decl.substring(colon + 1));
                if (type.isEmpty()) {
                    continue;
                }
                for (int n = 0; n < names; n++) {
                    if (!first) {
                        profile.append(',');
                    }
                    profile.append(type);
                    first = false;
                }
            }
        }
        return first ? "" : profile.append(')').toString();
    }

    private static String cleanType(String raw) {
        // Drop any default value, collapse whitespace, strip leading parameter modes.
        String t = raw.split(":=")[0].trim().replaceAll("\\s+", " ");
        boolean changed = true;
        while (changed) {
            changed = false;
            for (String mode : PARAM_MODES) {
                if (isWordAt(t, 0, mode) && t.length() > mode.length()) {
                    t = t.substring(mode.length()).trim();
                    changed = true;
                }
            }
        }
        return t;
    }

    private void extractCalls(ParseResult.Builder out, Deque<Scope> scopes, String line,
                              String file, int lineNo) {
        Scope sub = nearestSubprogram(scopes);
        if (sub == null) {
            return;
        }
        Matcher bare = BARE_CALL.matcher(line);
        if (bare.matches()) {
            emitCall(out, scopes, sub, bare.group(1), file, lineNo);
            return;
        }
        Matcher m = CALL.matcher(line);
        while (m.find()) {
            if (m.group(2) != null) {
                emitCall(out, scopes, sub, m.group(1), file, lineNo);
            }
        }
    }

    private void emitCall(ParseResult.Builder out, Deque<Scope> scopes, Scope sub, String full,
                          String file, int lineNo) {
        String simple = full.contains(".") ? full.substring(full.lastIndexOf('.') + 1) : full;
        // A name with its package can be a different procedure with the same last name.
        if (KEYWORDS.contains(simple.toLowerCase(Locale.ROOT)) || full.equalsIgnoreCase(sub.simpleName)) {
            return;
        }
        Relationship.Builder b = Relationship.builder(RelationshipKind.CALLS, sub.id, simple)
                .resolved(false)
                .location(new SourceLocation(file, lineNo, lineNo, 0, 0))
                .attribute(EvidenceKeys.CALL_NAME, simple);
        if (full.contains(".")) {
            b.attribute(EvidenceKeys.QUALIFIED_CALL_NAME, full);
            String first = full.substring(0, full.indexOf('.')).toLowerCase(Locale.ROOT);
            if (scopes.stream().anyMatch(s -> s.locals.contains(first))) {
                b.attribute(EvidenceKeys.QUALIFIER_IS_OBJECT, "true");
            }
        }
        out.relationship(b.build());
    }

    private static Scope nearestSubprogram(Deque<Scope> scopes) {
        for (Scope s : scopes) {
            if (s.isSubprogram()) {
                return s;
            }
        }
        return null;
    }

    // ---- package-state extraction ----

    /** A declarable object type: not a keyword and not an exception declaration. */
    private static boolean isDeclarableType(String typeName) {
        String lower = typeName.toLowerCase(Locale.ROOT);
        return !KEYWORDS.contains(lower) && !lower.equals("exception");
    }

    /** Emits a package-level state variable (or constant) entity. */
    private Entity emitStateVariable(ParseResult.Builder out, Scope pkg, String name, String typeName,
                                     boolean constant, boolean spec, String path, int lineNo) {
        String qn = pkg.qualifiedName + "." + name;
        SourceLocation loc = new SourceLocation(path, lineNo, lineNo, 0, 0);
        Entity.Builder b = Entity.builder(EntityKind.VARIABLE, name).qualifiedName(qn).language(LANGUAGE)
                .location(loc)
                .attribute("variableType", typeName)
                .attribute(Entity.Attributes.EXTERNALLY_EXPOSED, spec);
        if (constant) {
            b.attribute("constant", true);
        }
        applyPart(b, spec ? "spec" : "body", loc);
        Entity e = b.build();
        out.entity(e);
        out.relationship(Relationship.builder(RelationshipKind.CONTAINS, pkg.id, e.id()).build());
        return e;
    }

    /**
     * Emits an unresolved WRITES_TO candidate for an assignment target, unless the
     * target is a known local or parameter. The Ada lineage analyzer resolves the
     * candidate against the model's package-state variables (or drops it silently
     * — assignment to non-state is ordinary code, not a lineage gap).
     */
    private void emitStateWrite(ParseResult.Builder out, Deque<Scope> scopes, String target,
                                String path, int lineNo) {
        Scope from = scopes.peek();
        Scope sub = nearestSubprogram(scopes);
        String first = target.contains(".") ? target.substring(0, target.indexOf('.')) : target;
        if (sub != null && sub.locals.contains(first.toLowerCase(Locale.ROOT))) {
            return;
        }
        if (from == null || !from.touchedState.add("W|" + target.toLowerCase(Locale.ROOT))) {
            return;
        }
        out.relationship(Relationship.builder(RelationshipKind.WRITES_TO, from.id, target)
                .resolved(false)
                .location(new SourceLocation(path, lineNo, lineNo, 0, 0))
                .attribute(EvidenceKeys.STATE_NAME, target)
                .attribute(EvidenceKeys.ENCLOSING_PACKAGE, enclosingPackageQn(scopes))
                .build());
    }

    /**
     * Emits unresolved READS_FROM candidates: same-file package-state names found in
     * the statement (minus locals and the assignment target) and qualified dotted
     * references. Non-matching candidates are dropped by the analyzer.
     */
    private void emitStateReads(ParseResult.Builder out, Deque<Scope> scopes, Map<String, Entity> fileState,
                                String region, String path, int lineNo) {
        Scope from = scopes.peek();
        Scope sub = nearestSubprogram(scopes);
        if (from == null) {
            return;
        }
        for (Entity var : fileState.values()) {
            String lower = var.name().toLowerCase(Locale.ROOT);
            if (sub != null && sub.locals.contains(lower)) {
                continue; // shadowed by a local: honest exclusion
            }
            if (wordMatch(region, var.name())) {
                emitStateRead(out, scopes, from, var.name(), path, lineNo);
            }
        }
        Matcher q = QUALIFIED_REF.matcher(region);
        while (q.find()) {
            String dotted = q.group(1);
            String first = dotted.substring(0, dotted.indexOf('.'));
            if (sub != null && sub.locals.contains(first.toLowerCase(Locale.ROOT))) {
                continue;
            }
            emitStateRead(out, scopes, from, dotted, path, lineNo);
        }
    }

    private void emitStateRead(ParseResult.Builder out, Deque<Scope> scopes, Scope from, String target,
                               String path, int lineNo) {
        if (!from.touchedState.add("R|" + target.toLowerCase(Locale.ROOT))) {
            return;
        }
        out.relationship(Relationship.builder(RelationshipKind.READS_FROM, from.id, target)
                .resolved(false)
                .location(new SourceLocation(path, lineNo, lineNo, 0, 0))
                .attribute(EvidenceKeys.STATE_NAME, target)
                .attribute(EvidenceKeys.ENCLOSING_PACKAGE, enclosingPackageQn(scopes))
                .build());
    }

    private static String enclosingPackageQn(Deque<Scope> scopes) {
        for (Scope s : scopes) {
            if (s.kind == EntityKind.PACKAGE) {
                return s.qualifiedName;
            }
        }
        return "";
    }

    /** Case-insensitive whole-word occurrence check without per-call regex compilation. */
    private static boolean wordMatch(String text, String word) {
        String lowerText = text.toLowerCase(Locale.ROOT);
        String lowerWord = word.toLowerCase(Locale.ROOT);
        int idx = 0;
        while ((idx = lowerText.indexOf(lowerWord, idx)) >= 0) {
            boolean beforeOk = idx == 0 || !isIdentChar(lowerText.charAt(idx - 1));
            int after = idx + lowerWord.length();
            boolean afterOk = after >= lowerText.length() || !isIdentChar(lowerText.charAt(after));
            // A dotted suffix/prefix means it is part of a qualified name, handled separately.
            boolean notQualified = (idx == 0 || lowerText.charAt(idx - 1) != '.')
                    && (after >= lowerText.length() || lowerText.charAt(after) != '.');
            if (beforeOk && afterOk && notQualified) {
                return true;
            }
            idx = after;
        }
        return false;
    }

    private static boolean isIdentChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static String classifyType(String definition) {
        String d = definition.toLowerCase(Locale.ROOT);
        if (d.contains("record")) {
            return "record";
        }
        if (d.startsWith("(")) {
            return "enumeration";
        }
        if (d.contains("access")) {
            return "access";
        }
        if (d.contains("new ")) {
            return "derived";
        }
        return "type";
    }

    private static String fileName(String path) {
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(slash + 1) : path;
    }
}
