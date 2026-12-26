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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
        return "0.1.0";
    }

    @Override
    public boolean supports(ParseRequest request) {
        return request.extension().equals("py");
    }

    @Override
    public ParseResult parse(ParseRequest request) {
        ParseResult.Builder out = ParseResult.builder(LANGUAGE, request.relativePath());
        // One native parser per call: TSParser is not safe to share between threads.
        try (TSParser parser = new TSParser()) {
            if (!parser.setLanguage(new TreeSitterPython())) {
                return failed(request, "The Python grammar is not compatible with this tree-sitter version");
            }
            try (TSTree tree = parser.parseString(null, request.content())) {
                new Extraction(request, out).run(tree.getRootNode());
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

    /** Dotted module name for a path: {@code src/app/db.py} is {@code app.db}. */
    static String moduleName(String path) {
        String p = path.startsWith("src/") ? path.substring(4) : path;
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
        private final Set<String> seen = new HashSet<>();
        private final Map<String, List<Entity>> privateNames = new HashMap<>();

        Extraction(ParseRequest request, ParseResult.Builder out) {
            this.file = request.relativePath();
            // tree-sitter offsets are UTF-8 byte offsets, not String indexes.
            this.utf8 = request.content().getBytes(StandardCharsets.UTF_8);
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
                out.issue(ParseIssue.warning("Syntax errors; this file is only partly analyzed",
                        firstErrorLine(root)));
            }
            visit(root, moduleEntity, false, false);
            referencePrivateNames(root, moduleEntity);
        }

        /**
         * Links a private name to each place in this file that mentions it without a
         * call, such as {@code callback=_on_save}. The linker only matches calls and
         * types, so the dead-code detector would otherwise report the callback. The
         * match is by name within one file, so the edge is marked as inferred.
         */
        private void referencePrivateNames(TSNode root, Entity moduleEntity) {
            if (privateNames.isEmpty()) {
                return;
            }
            Set<String> linked = new HashSet<>();
            forEachDescendant(root, n -> {
                if (!n.getType().equals("identifier")) {
                    return;
                }
                int line = n.getStartPoint().getRow() + 1;
                for (Entity target : privateNames.getOrDefault(text(n), List.of())) {
                    SourceLocation own = target.location().orElseThrow();
                    boolean insideItself = line >= own.startLine() && line <= own.endLine();
                    if (!insideItself && linked.add(target.id())) {
                        out.relationship(Relationship.builder(RelationshipKind.REFERENCES,
                                        moduleEntity.id(), target.id())
                                .status(ResolutionStatus.INFERRED).location(location(n))
                                .attribute(EvidenceKeys.INFERRED, "true").build());
                    }
                }
            });
        }

        /** Walks statements outside function bodies. Declarations may sit in if/try blocks. */
        private void visit(TSNode node, Entity owner, boolean inClass, boolean decorated) {
            switch (node.getType()) {
                case "class_definition" -> visitClass(node, owner);
                case "function_definition" -> visitFunction(node, owner, inClass, decorated);
                case "import_statement" -> visitImport(node);
                case "import_from_statement" -> visitFromImport(node);
                default -> {
                    if (node.getType().equals("call")) {
                        call(node, owner);
                    }
                    boolean isDecorated = node.getType().equals("decorated_definition");
                    for (TSNode child : namedChildren(node)) {
                        visit(child, owner, inClass, isDecorated);
                    }
                }
            }
        }

        private void visitClass(TSNode node, Entity owner) {
            TSNode nameNode = node.getChildByFieldName("name");
            if (nameNode.isNull()) {
                return;
            }
            String name = text(nameNode);
            Entity type = Entity.builder(EntityKind.CLASS, name)
                    .qualifiedName(owner.qualifiedName() + "." + name).language(LANGUAGE)
                    .location(location(node))
                    .attribute(Entity.Attributes.VISIBILITY, visibility(name))
                    .attribute(Entity.Attributes.EXTERNALLY_EXPOSED, isPublic(name))
                    .attribute(Entity.Attributes.LINES_OF_CODE, location(node).lineSpan())
                    .build();
            add(type, owner);
            TSNode bases = node.getChildByFieldName("superclasses");
            for (TSNode base : bases.isNull() ? List.<TSNode>of() : namedChildren(bases)) {
                if (base.getType().equals("identifier") || base.getType().equals("attribute")) {
                    out.relationship(Relationship.builder(RelationshipKind.INHERITS, type.id(), text(base))
                            .resolved(false).location(location(base))
                            .attribute(EvidenceKeys.TYPE_NAME, text(base)).build());
                }
            }
            TSNode body = node.getChildByFieldName("body");
            if (!body.isNull()) {
                visit(body, type, true, false);
            }
        }

        private void visitFunction(TSNode node, Entity owner, boolean inClass, boolean decorated) {
            TSNode nameNode = node.getChildByFieldName("name");
            if (nameNode.isNull()) {
                return;
            }
            String name = text(nameNode);
            Entity function = Entity.builder(inClass ? EntityKind.METHOD : EntityKind.FUNCTION, name)
                    .qualifiedName(owner.qualifiedName() + "." + name).language(LANGUAGE)
                    .location(location(node))
                    .attribute(Entity.Attributes.VISIBILITY, visibility(name))
                    // A decorator can register a function with a framework, so a
                    // decorated function may have callers that are not in the source.
                    .attribute(Entity.Attributes.EXTERNALLY_EXPOSED, isPublic(name) || decorated)
                    .attribute(Entity.Attributes.LINES_OF_CODE, location(node).lineSpan())
                    .attribute(Entity.Attributes.CYCLOMATIC_COMPLEXITY, 1 + countDecisions(node))
                    .build();
            add(function, owner);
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
                importEdge(importedName(child), node);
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
                    importEdge(from.isEmpty() ? importedName(child) : from + "." + importedName(child), node);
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
                out.relationship(Relationship.builder(RelationshipKind.IMPORTS, fileEntity.id(), target)
                        .resolved(false).location(location(at))
                        .attribute(EvidenceKeys.TYPE_NAME, target).build());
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

        /** Adds an entity once: property setters and overloads repeat the same name. */
        private void add(Entity entity, Entity owner) {
            if (seen.add(entity.id())) {
                out.entity(entity);
                contains(owner, entity);
                if (!entity.boolAttribute(Entity.Attributes.EXTERNALLY_EXPOSED, false)) {
                    privateNames.computeIfAbsent(entity.name(), k -> new ArrayList<>()).add(entity);
                }
            }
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

    /**
     * Visits descendants in source order. A cursor moves to the next sibling in
     * constant time. Indexed child access is linear, which makes a node with many
     * children (a large list literal, or hostile input) take quadratic time.
     */
    private static void forEachDescendant(TSNode root, Consumer<TSNode> action) {
        try (TSTreeCursor cursor = new TSTreeCursor(root)) {
            int depth = 0;
            while (true) {
                if (cursor.gotoFirstChild()) {
                    depth++;
                } else {
                    while (depth > 0 && !cursor.gotoNextSibling()) {
                        cursor.gotoParent();
                        depth--;
                    }
                    if (depth == 0) {
                        return;
                    }
                }
                action.accept(cursor.currentNode());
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

    /** Names such as {@code __init__} are called by Python itself, so they are public. */
    private static boolean isPublic(String name) {
        return !name.startsWith("_") || (name.startsWith("__") && name.endsWith("__"));
    }

    private static String visibility(String name) {
        return isPublic(name) ? "public" : "private";
    }
}
