package com.codeatlas.parser.treesitter;

import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.EvidenceKeys;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.model.ResolutionStatus;
import com.codeatlas.model.SourceLocation;
import com.codeatlas.parser.api.ParseIssue;
import com.codeatlas.parser.api.ParseRequest;
import com.codeatlas.parser.api.ParseResult;
import com.codeatlas.parser.api.RepositoryParser;
import org.treesitter.TSNode;
import org.treesitter.TSParser;
import org.treesitter.TSTree;
import org.treesitter.TSTreeCursor;
import org.treesitter.TreeSitterPython;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Python parser built on the tree-sitter grammar.
 *
 * <p>It extracts modules, classes, functions, methods, imports, base classes and
 * call names. Python has no access modifiers, so a name without a leading
 * underscore counts as public. Functions nested inside other functions are not
 * separate entities; their calls belong to the enclosing function.
 *
 * <p>Call edges are required even for an outline: without them the dead-code
 * detector would report every private function as unused.
 */
public final class PythonParser implements RepositoryParser {

    static final String LANGUAGE = "python";

    private static final Set<String> DECISIONS = Set.of(
            "if_statement", "elif_clause", "for_statement", "while_statement", "except_clause",
            "case_clause", "conditional_expression", "boolean_operator", "for_in_clause", "if_clause");

    /** Nodes whose parameters, assignments and loop variables hide outer names. */
    private static final Set<String> SCOPES = Set.of(
            "function_definition", "lambda", "list_comprehension", "set_comprehension",
            "dictionary_comprehension", "generator_expression");

    /** Decorators that change how a function is called, but add no user that calls it. */
    private static final Set<String> PASSIVE_DECORATORS = Set.of("staticmethod", "classmethod");

    @Override
    public String languageId() {
        return LANGUAGE;
    }

    @Override
    public String displayName() {
        return "Python (tree-sitter)";
    }

    @Override
    public String parserVersion() {
        // 0.2.0: BOM handling, path-based module names, merged redefinitions,
        // scoped private references, syntax errors reported as failures.
        return "0.2.0";
    }

    @Override
    public boolean supports(ParseRequest request) {
        return request.extension().equals("py");
    }

    @Override
    public ParseResult parse(ParseRequest request) {
        ParseResult.Builder out = ParseResult.builder(LANGUAGE, request.relativePath());
        // tree-sitter drops a leading byte order mark and counts offsets without it.
        String source = request.content().startsWith("\uFEFF")
                ? request.content().substring(1) : request.content();
        // The grammar rejects some form feeds that Python accepts. A space has the same
        // width in UTF-8, so offsets and line numbers stay the same.
        source = source.replace('\f', ' ');
        try {
            NativeLibraries.ensureInstalled();
        } catch (IOException e) {
            return failed(request, "The native tree-sitter libraries could not be installed: " + e);
        }
        // One native parser per call: TSParser is not safe to share between threads.
        try (TSParser parser = new TSParser()) {
            if (!parser.setLanguage(new TreeSitterPython())) {
                return failed(request, "The Python grammar is not compatible with this tree-sitter version");
            }
            try (TSTree tree = parser.parseString(null, source)) {
                new Extraction(request, source, out).run(tree.getRootNode());
            }
            return out.build();
        } catch (RuntimeException | LinkageError | StackOverflowError e) {
            // The native library may be missing or blocked, or the input may be
            // hostile. Report the file as failed and let the scan continue.
            return failed(request, "Python parsing failed: " + e);
        }
    }

    private static ParseResult failed(ParseRequest request, String message) {
        return ParseResult.builder(LANGUAGE, request.relativePath())
                .entity(fileEntity(request))
                .issue(ParseIssue.error(message, 0))
                .build();
    }

    private static Entity fileEntity(ParseRequest request) {
        String path = request.relativePath();
        return Entity.builder(EntityKind.FILE, path.substring(path.lastIndexOf('/') + 1))
                .qualifiedName(path).language(LANGUAGE)
                .location(SourceLocation.ofFile(path))
                .attribute(Entity.Attributes.FILE_HASH, request.contentHash())
                .build();
    }

    /**
     * Dotted module name for a path: {@code src/app/db.py} is {@code src.app.db}. The
     * full path stays in the name, so {@code app.py} and {@code src/app.py} differ. The
     * linker matches the import {@code app.db} to it, because {@code src} is a source root.
     */
    static String moduleName(String path) {
        String p = path;
        p = p.endsWith(".py") ? p.substring(0, p.length() - 3) : p;
        if (p.endsWith("/__init__")) {
            p = p.substring(0, p.length() - "/__init__".length());
        }
        return p.replace('/', '.');
    }

    /** State for one file, so the parser itself stays stateless. */
    private static final class Extraction {
        private final String file;
        private final byte[] utf8;
        private final ParseResult.Builder out;
        private final Entity fileEntity;
        private final String module;
        private final Map<String, Declaration> declared = new LinkedHashMap<>();
        /** Local name of each import and the absolute name it stands for. */
        private final Map<String, String> imports = new HashMap<>();

        Extraction(ParseRequest request, String source, ParseResult.Builder out) {
            this.file = request.relativePath();
            // tree-sitter offsets are UTF-8 byte offsets, not String indexes.
            this.utf8 = source.getBytes(StandardCharsets.UTF_8);
            this.out = out;
            this.fileEntity = fileEntity(request);
            this.module = moduleName(file);
        }

        void run(TSNode root) {
            out.entity(fileEntity);
            Entity moduleEntity = Entity.builder(EntityKind.NAMESPACE, simpleName(module))
                    .qualifiedName(module).language(LANGUAGE)
                    .location(SourceLocation.ofFile(file))
                    .build();
            out.entity(moduleEntity);
            contains(fileEntity, moduleEntity);
            if (root.hasError()) {
                // An error, not a warning: the pipeline only counts errors, and a file
                // that lost declarations must not be shown as completely analyzed.
                out.issue(ParseIssue.error("Syntax errors; this file is only partly analyzed",
                        firstErrorLine(root)));
            }
            visit(root, moduleEntity);
            declared.values().forEach(d -> out.entity(d.entity));
            referencePrivateNames(root, moduleEntity);
        }

        /**
         * Links a private name to the places that mention it without a call, such as
         * {@code callback=_on_save}. The linker only matches calls and types, so the
         * dead-code detector would otherwise report the callback.
         *
         * <p>A bare name reaches module-level declarations, unless a local variable or
         * parameter hides it. An attribute ({@code self._run}) reaches class members; the
         * receiver type is unknown, so every member with that name in this file is
         * linked and the edge is marked as inferred. An attribute of an imported module
         * ({@code jobs._run}) is left for the linker, which sees the other files.
         */
        private void referencePrivateNames(TSNode root, Entity moduleEntity) {
            Map<String, List<Declaration>> privateNames = new HashMap<>();
            for (Declaration d : declared.values()) {
                if (!d.entity.boolAttribute(Entity.Attributes.EXTERNALLY_EXPOSED, false)) {
                    privateNames.computeIfAbsent(d.entity.name(), k -> new ArrayList<>()).add(d);
                }
            }
            if (privateNames.isEmpty() && imports.isEmpty()) {
                return;
            }
            List<Use> uses = new ArrayList<>();
            Map<Integer, Set<String>> locals = new HashMap<>();
            Map<Integer, Set<String>> globals = new HashMap<>();
            Set<String> external = new HashSet<>();
            walk(root, (n, ancestors) -> {
                if (!n.getType().equals("identifier")) {
                    return;
                }
                String name = text(n);
                if (isPublic(name)) {
                    return;
                }
                Role role = role(n, ancestors);
                if (role == Role.ATTRIBUTE) {
                    externalReference(n, ancestors, name, moduleEntity, external);
                }
                if (!privateNames.containsKey(name) || role == Role.IGNORED) {
                    return;
                }
                List<Integer> scopes = scopes(n, ancestors);
                if (role == Role.BINDING || role == Role.GLOBAL) {
                    if (!scopes.isEmpty()) {
                        (role == Role.BINDING ? locals : globals)
                                .computeIfAbsent(scopes.get(0), k -> new HashSet<>()).add(name);
                    }
                    return;
                }
                uses.add(new Use(n, name, role == Role.ATTRIBUTE, inClassBody(ancestors), scopes));
            });
            globals.forEach((scope, names) -> locals.getOrDefault(scope, new HashSet<>()).removeAll(names));

            Set<String> linked = new HashSet<>();
            for (Use use : uses) {
                boolean hidden = !use.attribute() && use.scopes().stream()
                        .anyMatch(s -> locals.getOrDefault(s, Set.of()).contains(use.name()));
                if (hidden) {
                    continue;
                }
                int line = use.node().getStartPoint().getRow() + 1;
                for (Declaration target : privateNames.get(use.name())) {
                    boolean reachable = target.member ? use.attribute() || use.inClassBody() : !use.attribute();
                    if (reachable && !linked.contains(target.entity.id()) && !target.contains(line)) {
                        linked.add(target.entity.id());
                        out.relationship(Relationship.builder(RelationshipKind.REFERENCES,
                                        moduleEntity.id(), target.entity.id())
                                .status(ResolutionStatus.INFERRED).location(location(use.node()))
                                .attribute(EvidenceKeys.INFERRED, "true").build());
                    }
                }
            }
        }

        /** Emits {@code jobs._run} as an unresolved reference when {@code jobs} is an import. */
        private void externalReference(TSNode n, Deque<TSNode> ancestors, String name, Entity from,
                                       Set<String> emitted) {
            Iterator<TSNode> up = ancestors.iterator();
            TSNode attribute = up.next();
            TSNode parent = up.hasNext() ? up.next() : null;
            if (parent != null && parent.getType().equals("call") && isField(attribute, parent, "function")) {
                return; // already a CALLS edge
            }
            TSNode object = attribute.getChildByFieldName("object");
            TSNode base = object;
            while (!base.isNull() && base.getType().equals("attribute")) {
                base = base.getChildByFieldName("object");
            }
            if (base.isNull() || !base.getType().equals("identifier")) {
                return;
            }
            String root = text(base);
            String module = imports.get(root);
            if (module == null) {
                return;
            }
            String target = module + text(object).substring(root.length()) + "." + name;
            if (emitted.add(target)) {
                out.relationship(symbol(RelationshipKind.REFERENCES, from.id(), target, n));
            }
        }

        private Relationship symbol(RelationshipKind kind, String fromId, String target, TSNode at) {
            return Relationship.builder(kind, fromId, target)
                    .resolved(false).location(location(at))
                    .attribute(EvidenceKeys.TYPE_NAME, target)
                    .attribute(EvidenceKeys.SYMBOL_NAME, target).build();
        }

        /** What an identifier does at its position in the tree. */
        private Role role(TSNode n, Deque<TSNode> ancestors) {
            Iterator<TSNode> up = ancestors.iterator();
            TSNode parent = up.next();
            TSNode grandparent = up.hasNext() ? up.next() : null;
            return switch (parent.getType()) {
                case "function_definition", "class_definition", "default_parameter",
                     "typed_default_parameter", "named_expression" ->
                        isField(n, parent, "name") ? Role.BINDING : Role.NAME;
                case "parameters", "lambda_parameters", "typed_parameter", "list_splat_pattern",
                     "dictionary_splat_pattern", "pattern_list", "tuple_pattern", "list_pattern",
                     "as_pattern_target", "aliased_import" -> Role.BINDING;
                case "assignment", "augmented_assignment", "for_statement", "for_in_clause" ->
                        isField(n, parent, "left") ? Role.BINDING : Role.NAME;
                case "keyword_argument", "keyword_pattern" ->
                        n.getStartByte() == parent.getStartByte() ? Role.IGNORED : Role.NAME;
                case "global_statement", "nonlocal_statement" -> Role.GLOBAL;
                case "dotted_name" -> importRole(parent, grandparent);
                case "attribute" -> {
                    if (!isField(n, parent, "attribute")) {
                        yield Role.NAME;
                    }
                    yield grandparent != null && isTarget(parent, grandparent) ? Role.IGNORED : Role.ATTRIBUTE;
                }
                default -> Role.NAME;
            };
        }

        private Role importRole(TSNode dottedName, TSNode parent) {
            if (parent == null) {
                return Role.NAME;
            }
            return switch (parent.getType()) {
                case "import_from_statement" ->
                        isField(dottedName, parent, "module_name") ? Role.IGNORED : Role.BINDING;
                case "import_statement" -> Role.BINDING;
                case "aliased_import", "relative_import" -> Role.IGNORED;
                default -> Role.NAME;
            };
        }

        /** Whether the node is written to: {@code other._x = 1} does not use a method {@code _x}. */
        private static boolean isTarget(TSNode node, TSNode parent) {
            return switch (parent.getType()) {
                case "assignment", "augmented_assignment", "for_statement", "for_in_clause" ->
                        isField(node, parent, "left");
                case "pattern_list", "tuple_pattern", "list_pattern", "list_splat_pattern",
                     "as_pattern_target" -> true;
                default -> false;
            };
        }

        private static boolean isField(TSNode node, TSNode parent, String field) {
            TSNode child = parent.getChildByFieldName(field);
            return !child.isNull() && child.getStartByte() == node.getStartByte()
                    && child.getEndByte() == node.getEndByte();
        }

        /** Start offsets of the scopes around an identifier, innermost first. */
        private static List<Integer> scopes(TSNode n, Deque<TSNode> ancestors) {
            List<Integer> scopes = new ArrayList<>();
            boolean first = true;
            for (TSNode a : ancestors) {
                // A function's own name belongs to the scope around the function.
                boolean ownName = first && a.getType().equals("function_definition") && isField(n, a, "name");
                if (!ownName && SCOPES.contains(a.getType())) {
                    scopes.add(a.getStartByte());
                }
                first = false;
            }
            return scopes;
        }

        private static boolean inClassBody(Deque<TSNode> ancestors) {
            for (TSNode a : ancestors) {
                switch (a.getType()) {
                    case "class_definition" -> {
                        return true;
                    }
                    case "function_definition", "lambda" -> {
                        return false;
                    }
                    default -> { }
                }
            }
            return false;
        }

        /**
         * Visits everything outside function bodies. Declarations may sit in if/try blocks.
         * The pending nodes are kept on the heap: with recursion, one long expression
         * could overflow the stack and lose the whole file.
         */
        private void visit(TSNode root, Entity moduleEntity) {
            Deque<Step> pending = new ArrayDeque<>();
            pending.push(new Step(root, moduleEntity, false, List.of()));
            while (!pending.isEmpty()) {
                Step step = pending.pop();
                TSNode node = step.node();
                switch (node.getType()) {
                    case "class_definition" -> {
                        Entity type = visitClass(node, step.owner(), step.decorators());
                        TSNode body = node.getChildByFieldName("body");
                        if (type != null && !body.isNull()) {
                            pending.push(new Step(body, type, true, List.of()));
                        }
                    }
                    case "function_definition" ->
                            visitFunction(node, step.owner(), step.inClass(), step.decorators());
                    case "import_statement" -> visitImport(node);
                    case "import_from_statement" -> visitFromImport(node);
                    default -> {
                        if (node.getType().equals("call")) {
                            call(node, step.owner());
                        }
                        List<TSNode> children = namedChildren(node);
                        List<String> decorators = node.getType().equals("decorated_definition")
                                ? decorators(children) : List.of();
                        for (int i = children.size() - 1; i >= 0; i--) {
                            pending.push(new Step(children.get(i), step.owner(), step.inClass(), decorators));
                        }
                    }
                }
            }
        }

        /** Source text of each decorator without the {@code @}. */
        private List<String> decorators(List<TSNode> children) {
            List<String> names = new ArrayList<>();
            for (TSNode child : children) {
                if (child.getType().equals("decorator")) {
                    namedChildren(child).stream().filter(c -> !c.getType().equals("comment"))
                            .findFirst().ifPresent(c -> names.add(text(c)));
                }
            }
            return names;
        }

        private Entity visitClass(TSNode node, Entity owner, List<String> decorators) {
            TSNode nameNode = node.getChildByFieldName("name");
            if (nameNode.isNull()) {
                return null;
            }
            String name = text(nameNode);
            Entity type = Entity.builder(EntityKind.CLASS, name)
                    .qualifiedName(owner.qualifiedName() + "." + name).language(LANGUAGE)
                    .location(location(node))
                    .attribute(Entity.Attributes.VISIBILITY, visibility(name))
                    .attribute(Entity.Attributes.EXTERNALLY_EXPOSED, isPublic(name) || hasUnseenUsers(decorators))
                    .attribute(Entity.Attributes.LINES_OF_CODE, location(node).lineSpan())
                    .build();
            declare(type, owner, false);
            TSNode bases = node.getChildByFieldName("superclasses");
            for (TSNode base : bases.isNull() ? List.<TSNode>of() : namedChildren(bases)) {
                if (base.getType().equals("identifier") || base.getType().equals("attribute")) {
                    out.relationship(Relationship.builder(RelationshipKind.INHERITS, type.id(), text(base))
                            .resolved(false).location(location(base))
                            .attribute(EvidenceKeys.TYPE_NAME, text(base)).build());
                }
            }
            return type;
        }

        private void visitFunction(TSNode node, Entity owner, boolean inClass, List<String> decorators) {
            TSNode nameNode = node.getChildByFieldName("name");
            if (nameNode.isNull()) {
                return;
            }
            String name = text(nameNode);
            Entity function = Entity.builder(inClass ? EntityKind.METHOD : EntityKind.FUNCTION, name)
                    .qualifiedName(owner.qualifiedName() + "." + name).language(LANGUAGE)
                    .location(location(node))
                    .attribute(Entity.Attributes.VISIBILITY, visibility(name))
                    .attribute(Entity.Attributes.EXTERNALLY_EXPOSED, isPublic(name) || hasUnseenUsers(decorators))
                    .attribute(Entity.Attributes.LINES_OF_CODE, location(node).lineSpan())
                    .attribute(Entity.Attributes.CYCLOMATIC_COMPLEXITY, 1 + countDecisions(node))
                    .build();
            declare(function, owner, decorators.stream().anyMatch(Extraction::isOverload));
            forEachDescendant(node, n -> {
                switch (n.getType()) {
                    case "call" -> call(n, function);
                    case "import_statement" -> visitImport(n);
                    case "import_from_statement" -> visitFromImport(n);
                    default -> { }
                }
            });
        }

        private void visitImport(TSNode node) {
            for (TSNode child : namedChildren(node)) {
                String name = importedName(child);
                importEdge(name, node);
                TSNode alias = child.getChildByFieldName("alias");
                String root = name.contains(".") ? name.substring(0, name.indexOf('.')) : name;
                imports.put(alias.isNull() ? root : text(alias), alias.isNull() ? root : name);
            }
        }

        private void visitFromImport(TSNode node) {
            TSNode moduleNode = node.getChildByFieldName("module_name");
            if (moduleNode.isNull()) {
                return;
            }
            String from = absolute(text(moduleNode));
            boolean named = false;
            for (TSNode child : namedChildren(node)) {
                String type = child.getType();
                if (child.getStartByte() != moduleNode.getStartByte()
                        && (type.equals("dotted_name") || type.equals("aliased_import"))) {
                    String name = importedName(child);
                    String target = from.isEmpty() ? name : from + "." + name;
                    importEdge(target, node);
                    TSNode alias = child.getChildByFieldName("alias");
                    imports.put(alias.isNull() ? name : text(alias), target);
                    named = true;
                }
            }
            if (!named) {
                importEdge(from, node); // from x import *
            }
        }

        private String importedName(TSNode node) {
            return node.getType().equals("aliased_import") ? text(node.getChildByFieldName("name")) : text(node);
        }

        /** Rewrites a relative import ({@code ..db}) as an absolute module name. */
        private String absolute(String name) {
            int dots = 0;
            while (dots < name.length() && name.charAt(dots) == '.') {
                dots++;
            }
            if (dots == 0) {
                return name;
            }
            String base = module;
            // In __init__.py the module is already the package, so go up one less.
            int up = file.endsWith("__init__.py") ? dots - 1 : dots;
            for (int i = 0; i < up; i++) {
                base = base.contains(".") ? base.substring(0, base.lastIndexOf('.')) : "";
            }
            String rest = name.substring(dots).strip();
            if (rest.isEmpty()) {
                return base;
            }
            return base.isEmpty() ? rest : base + "." + rest;
        }

        private void importEdge(String target, TSNode at) {
            if (!target.isEmpty()) {
                out.relationship(symbol(RelationshipKind.IMPORTS, fileEntity.id(), target, at));
            }
        }

        private void call(TSNode node, Entity caller) {
            TSNode target = node.getChildByFieldName("function");
            TSNode nameNode = target.isNull() || !target.getType().equals("attribute")
                    ? target : target.getChildByFieldName("attribute");
            if (nameNode.isNull() || !nameNode.getType().equals("identifier")) {
                return; // a computed target, such as handlers[key]()
            }
            out.relationship(Relationship.builder(RelationshipKind.CALLS, caller.id(), text(nameNode))
                    .resolved(false).location(location(node))
                    .attribute(EvidenceKeys.CALL_NAME, text(nameNode)).build());
        }

        /**
         * Records a declaration. Python may repeat a name: overload stubs, property
         * setters, or one definition per branch. They become one entity. A stub gives
         * way to the implementation; otherwise the most complex definition is kept, so
         * a hotspot is never replaced by a simpler definition of the same name.
         */
        private void declare(Entity entity, Entity owner, boolean stub) {
            Declaration existing = declared.get(entity.id());
            if (existing == null) {
                declared.put(entity.id(), new Declaration(entity, stub, owner.kind() == EntityKind.CLASS));
                contains(owner, entity);
                return;
            }
            existing.sites.add(entity.location().orElseThrow());
            if (stub) {
                return;
            }
            existing.entity = existing.stub ? entity : merge(existing.entity, entity);
            existing.stub = false;
        }

        private static Entity merge(Entity a, Entity b) {
            String complexity = Entity.Attributes.CYCLOMATIC_COMPLEXITY;
            Entity kept = b.intAttribute(complexity, 0) > a.intAttribute(complexity, 0) ? b : a;
            String exposed = Entity.Attributes.EXTERNALLY_EXPOSED;
            return kept.toBuilder()
                    .attribute(exposed, a.boolAttribute(exposed, false) || b.boolAttribute(exposed, false))
                    .build();
        }

        private static boolean isOverload(String decorator) {
            return decorator.equals("overload") || decorator.endsWith(".overload");
        }

        /**
         * A decorator can register a function or class with a framework, so it may have
         * users that are not in the source. A property and its setter are used by plain
         * attribute access, which leaves no call to link, so they count as used too.
         */
        private static boolean hasUnseenUsers(List<String> decorators) {
            return decorators.stream().anyMatch(d -> !PASSIVE_DECORATORS.contains(d) && !isOverload(d));
        }

        private void contains(Entity from, Entity to) {
            out.relationship(Relationship.builder(RelationshipKind.CONTAINS, from.id(), to.id()).build());
        }

        private int countDecisions(TSNode node) {
            int[] count = {0};
            forEachDescendant(node, n -> {
                if (DECISIONS.contains(n.getType())) {
                    count[0]++;
                }
            });
            return count[0];
        }

        private int firstErrorLine(TSNode root) {
            int[] line = {0};
            forEachDescendant(root, n -> {
                if (line[0] == 0 && (n.isError() || n.isMissing())) {
                    line[0] = n.getStartPoint().getRow() + 1;
                }
            });
            return line[0];
        }

        private String text(TSNode node) {
            return new String(utf8, node.getStartByte(), node.getEndByte() - node.getStartByte(),
                    StandardCharsets.UTF_8);
        }

        private SourceLocation location(TSNode node) {
            return SourceLocation.of(file, node.getStartPoint().getRow() + 1, node.getEndPoint().getRow() + 1);
        }
    }

    /** One pending node of the walk outside function bodies. */
    private record Step(TSNode node, Entity owner, boolean inClass, List<String> decorators) {
    }

    /** A mention of a private name; scopes are start offsets, innermost first. */
    private record Use(TSNode node, String name, boolean attribute, boolean inClassBody, List<Integer> scopes) {
    }

    private enum Role { NAME, ATTRIBUTE, BINDING, GLOBAL, IGNORED }

    /** One entity and every place in the file that declares it. */
    private static final class Declaration {
        private Entity entity;
        private boolean stub;
        private final boolean member;
        private final List<SourceLocation> sites = new ArrayList<>();

        Declaration(Entity entity, boolean stub, boolean member) {
            this.entity = entity;
            this.stub = stub;
            this.member = member;
            this.sites.add(entity.location().orElseThrow());
        }

        boolean contains(int line) {
            return sites.stream().anyMatch(s -> line >= s.startLine() && line <= s.endLine());
        }
    }

    private static void forEachDescendant(TSNode root, Consumer<TSNode> action) {
        walk(root, (node, ancestors) -> action.accept(node));
    }

    /**
     * Visits descendants in source order, with their ancestors (nearest first). A cursor moves to the next sibling in
     * constant time. Indexed child access is linear, which makes a node with many
     * children (a large list literal, or hostile input) take quadratic time.
     */
    private static void walk(TSNode root, BiConsumer<TSNode, Deque<TSNode>> action) {
        try (TSTreeCursor cursor = new TSTreeCursor(root)) {
            Deque<TSNode> ancestors = new ArrayDeque<>();
            TSNode current = root;
            while (true) {
                if (cursor.gotoFirstChild()) {
                    ancestors.push(current);
                } else {
                    while (!ancestors.isEmpty() && !cursor.gotoNextSibling()) {
                        cursor.gotoParent();
                        ancestors.pop();
                    }
                    if (ancestors.isEmpty()) {
                        return;
                    }
                }
                current = cursor.currentNode();
                action.accept(current, ancestors);
            }
        }
    }

    /** Named children of a node, read with a cursor for the same reason. */
    private static List<TSNode> namedChildren(TSNode node) {
        List<TSNode> children = new ArrayList<>();
        try (TSTreeCursor cursor = new TSTreeCursor(node)) {
            boolean more = cursor.gotoFirstChild();
            while (more) {
                TSNode child = cursor.currentNode();
                if (child.isNamed()) {
                    children.add(child);
                }
                more = cursor.gotoNextSibling();
            }
        }
        return children;
    }

    private static String simpleName(String qualified) {
        return qualified.substring(qualified.lastIndexOf('.') + 1);
    }

    /**
     * Names such as {@code __init__} are called by Python itself, and names such as
     * {@code _generate_next_value_} by its standard library, so both are public.
     */
    private static boolean isPublic(String name) {
        return !name.startsWith("_") || (name.startsWith("__") && name.endsWith("__"))
                || name.matches("_[^_](.*[^_])?_");
    }

    private static String visibility(String name) {
        return isPublic(name) ? "public" : "private";
    }
}
