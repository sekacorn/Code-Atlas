package com.codeatlas.parser.treesitter;

import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.EvidenceKeys;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.model.ResolutionStatus;
import com.codeatlas.model.SourceLocation;
import com.codeatlas.parser.api.FileLimitException;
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
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;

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

    /** The longest accepted name, import or dotted reference, in UTF-8 bytes. */
    static final int MAX_NAME = 1_000;

    /** The most text for the names that one file uses without a call, and the most lines for one name. */
    private static final int MAX_NAMES_TEXT = 400_000;
    private static final int MAX_NAME_LINES = 50;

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
        // 0.3.0: limits for names and stored text.
        // 0.4.0: the full name of a call, a base class and a name that a module passes on.
        return "0.4.0";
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
                new Extraction(request, source, tree.getRootNode(), out).run();
            }
            return out.build();
        } catch (FileLimitException e) {
            return failed(request, e.getMessage());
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
        private final TSNode nativeRoot;
        private final SyntaxTree tree;
        private final ParseResult.Builder out;
        private final Entity fileEntity;
        private final String module;
        private final Map<String, Declaration> declared = new LinkedHashMap<>();
        /** Local name of each import and the absolute name it stands for. */
        private final Map<String, String> imports = new HashMap<>();
        /** The first name of each attribute chain that was already followed, or null; see chainRoot. */
        private final Map<Integer, String> chainRoots = new HashMap<>();
        private final Meanings meanings = new Meanings();

        Extraction(ParseRequest request, String source, TSNode root, ParseResult.Builder out) {
            this.file = request.relativePath();
            // tree-sitter offsets are UTF-8 byte offsets, not String indexes.
            this.utf8 = source.getBytes(StandardCharsets.UTF_8);
            this.nativeRoot = root;
            this.tree = new SyntaxTree(root, utf8);
            this.out = out;
            this.fileEntity = fileEntity(request);
            this.module = moduleName(file);
        }

        void run() {
            out.entity(fileEntity);
            Entity moduleEntity = Entity.builder(EntityKind.NAMESPACE, simpleName(module))
                    .qualifiedName(module).language(LANGUAGE)
                    .location(SourceLocation.ofFile(file))
                    .build();
            out.entity(moduleEntity);
            collectMeanings();
            out.relationship(Relationship.builder(RelationshipKind.CONTAINS, fileEntity.id(), moduleEntity.id())
                    .attribute(EvidenceKeys.NAMES_IN_FILE, namesInFile(moduleEntity)).build());
            if (nativeRoot.hasError()) {
                // An error, not a warning: the pipeline only counts errors, and a file
                // that lost declarations must not be shown as completely analyzed.
                out.issue(ParseIssue.error("Syntax errors; this file is only partly analyzed",
                        firstErrorLine()));
            }
            visit(moduleEntity);
            declared.values().forEach(d -> out.entity(d.entity));
            referencePrivateNames(moduleEntity);
        }

        /** Finds everything in the file that gives a meaning to a name. */
        private void collectMeanings() {
            walk((n, parent) -> {
                Scope scope = parent == null ? null : parent.classBody != null ? parent.classBody : parent.scope;
                switch (tree.type(n)) {
                    case "import_statement" -> forEachImport(n, (local, target) -> meanings.add(local, target, scope));
                    case "import_from_statement" -> {
                        if (!forEachFromImport(n, (local, target) -> meanings.add(local, target, scope))) {
                            meanings.hideAll(); // from x import * can replace every name
                        }
                    }
                    case "identifier" -> {
                        if (tree.length(n) <= MAX_NAME) {
                            collectMeaning(n, parent);
                        }
                    }
                    default -> { }
                }
            });
        }

        private void collectMeaning(int n, Ancestor parent) {
            String type = parent.type;
            if (type.equals("aliased_import") || type.equals("dotted_name") && parent.parent.type.contains("import")) {
                return; // see forEachImport
            }
            if ((type.equals("function_definition") || type.equals("class_definition")) && tree.isField(n, "name")) {
                Ancestor around = parent.parent;
                boolean ofModule = around.scope == null && around.classBody == null;
                meanings.add(text(n), ofModule ? module + "." + text(n) : null,
                        around.classBody != null ? around.classBody : around.scope);
                return;
            }
            Role role = role(n, parent);
            if (role == Role.GLOBAL || type.equals("named_expression") && role == Role.BINDING) {
                meanings.add(text(n), null, null);
            } else if (role == Role.BINDING || bindsInOtherWays(n, parent)) {
                meanings.add(text(n), null, parent.classBody != null ? parent.classBody : parent.scope);
            }
        }

        /** Forms that {@link #role} does not need for private names, such as {@code case x} and {@code del x}. */
        private boolean bindsInOtherWays(int n, Ancestor parent) {
            Ancestor around = parent;
            for (int i = 0; i < 5 && Set.of("tuple", "list", "list_splat", "parenthesized_expression", "expression_list")
                    .contains(around.type); i++) {
                around = around.parent;
            }
            String outer = parent.parent == null ? "" : parent.parent.type;
            return switch (around.type) {
                case "as_pattern_target", "delete_statement", "splat_pattern" -> true;
                case "as_pattern" -> tree.start(n) != tree.start(parent.node);
                case "except_clause", "except_group_clause" -> tree.isField(n, "alias");
                // "case x" gives x a value, but "case x.Y" and "case X()" only read a name.
                case "dotted_name" -> tree.start(n) == tree.start(parent.node)
                        && tree.end(n) == tree.end(parent.node) && !outer.equals("class_pattern");
                case "type" -> outer.equals("type_parameter") ? declaresTypeParameter(parent.parent)
                        : outer.equals("type_alias_statement") && isLeft(parent.node, parent.parent.node);
                default -> false;
            };
        }

        /** The brackets of {@code def f[T]} and {@code type A[T]} declare T, but {@code dict[str, T]} only uses it. */
        private boolean declaresTypeParameter(Ancestor brackets) {
            Ancestor around = brackets.parent;
            if (around == null || !around.type.equals("generic_type")) {
                return true;
            }
            Ancestor alias = around.parent == null ? null : around.parent.parent;
            return alias != null && alias.type.equals("type_alias_statement") && isLeft(around.node, alias.node);
        }

        private boolean isLeft(int node, int alias) {
            return tree.start(node) == tree.start(tree.child(alias, "left"));
        }

        /** One declaration that is open at the current place. Everything in a function belongs to the function. */
        private record Owner(String id, String name, boolean function, int end) {
        }

        /** The uses of certain names that no other fact has, see {@link EvidenceKeys#NAMES_IN_FILE}, or null. */
        private String namesInFile(Entity moduleEntity) {
            Map<String, Set<Integer>> found = new LinkedHashMap<>();
            Deque<Owner> owners = new ArrayDeque<>(List.of(new Owner(moduleEntity.id(), module, false, Integer.MAX_VALUE)));
            int[] size = {0};
            walk((n, parent) -> {
                String type = tree.type(n);
                boolean declaration = type.equals("function_definition") || type.equals("class_definition");
                if (!declaration && !type.equals("identifier")) {
                    return;
                }
                while (owners.peek().end() <= tree.start(n)) {
                    owners.pop();
                }
                Owner owner = owners.peek();
                if (declaration) {
                    int nameNode = tree.child(n, "name");
                    if (!owner.function() && nameNode != SyntaxTree.NONE) {
                        String name = owner.name() + "." + text(nameNode);
                        boolean function = type.equals("function_definition");
                        EntityKind kind = !function ? EntityKind.CLASS
                                : owners.size() > 1 ? EntityKind.METHOD : EntityKind.FUNCTION;
                        owners.push(new Owner(Entity.stableId(LANGUAGE, kind, name), name, function, tree.end(n)));
                    }
                    return;
                }
                String use = role(n, parent) == Role.NAME && !bindsInOtherWays(n, parent)
                        ? nameUse(n, parent, owner) : null;
                if (use != null && size[0] < MAX_NAMES_TEXT) {
                    Set<Integer> lines = found.computeIfAbsent(use, k -> new TreeSet<>());
                    size[0] += lines.isEmpty() ? use.length() + 8 : 8;
                    if (lines.size() < MAX_NAME_LINES) {
                        lines.add(tree.startLine(n));
                    }
                }
            });
            return found.isEmpty() ? null : found.entrySet().stream().map(e -> e.getKey() + "\t" + e.getValue().stream()
                    .map(String::valueOf).collect(Collectors.joining(","))).collect(Collectors.joining("\n"));
        }

        /** One use without its line, or null when the name is not certain or another fact has it. */
        private String nameUse(int n, Ancestor parent, Owner owner) {
            int whole = n;
            Ancestor around = parent;
            while (around.type.equals("attribute") && tree.isField(whole, "object")) {
                whole = around.node;
                around = around.parent;
            }
            if (around.type.equals("call") && tree.isField(whole, "function")) {
                return null; // a CALLS edge
            }
            boolean base = around.type.equals("argument_list") && around.parent.type.equals("class_definition");
            if (base && !owner.function() || around.type.equals("aliased_import")) {
                return null; // an INHERITS edge
            }
            String name = absoluteName(whole);
            return name == null ? null : (base ? "subclass" : form(around)) + "\t" + owner.id() + "\t" + name;
        }

        /** How the code uses a name. A type hint can be deep, as in {@code dict[str, Option | None]}. */
        private String form(Ancestor around) {
            if (around.type.equals("decorator")) {
                return "decorator";
            }
            Ancestor at = around;
            for (int i = 0; i < 12 && at != null; i++, at = at.parent) {
                if (at.type.equals("type")) {
                    return "hint";
                }
                if (at.type.equals("call")) {
                    int function = tree.child(at.node, "function");
                    boolean check = tree.length(function) == "isinstance".length()
                            && Set.of("isinstance", "issubclass").contains(text(function));
                    return check ? "check" : "name";
                }
            }
            return "name";
        }

        /** The full name that {@code a} or {@code a.b.c} stands for, or null when it is not certain. */
        private String absoluteName(int node) {
            int length = tree.length(node);
            boolean attribute = tree.type(node).equals("attribute");
            if (length > MAX_NAME || !attribute && !tree.type(node).equals("identifier")) {
                return null;
            }
            String root = attribute ? chainRoot(node) : text(node);
            String meaning = root == null ? null : meanings.of(root, tree.start(node));
            if (meaning == null) {
                return null;
            }
            String name = meaning + text(node).substring(root.length());
            return name.length() <= MAX_NAME && name.chars().allMatch(c -> c == '.' || Character.isJavaIdentifierPart(c))
                    ? name : null;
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
        private void referencePrivateNames(Entity moduleEntity) {
            Map<String, PrivateName> privateNames = new HashMap<>();
            for (Declaration d : declared.values()) {
                if (!d.entity.boolAttribute(Entity.Attributes.EXTERNALLY_EXPOSED, false)) {
                    privateNames.computeIfAbsent(d.entity.name(), k -> new PrivateName()).add(d);
                }
            }
            if (privateNames.isEmpty() && imports.isEmpty()) {
                return;
            }
            List<Use> uses = new ArrayList<>();
            Set<String> external = new HashSet<>();
            walk((n, parent) -> {
                if (!tree.type(n).equals("identifier")) {
                    return;
                }
                String name = name(n);
                if (isPublic(name)) {
                    return;
                }
                Role role = role(n, parent);
                if (role == Role.ATTRIBUTE) {
                    externalReference(n, parent, name, moduleEntity, external);
                }
                PrivateName target = privateNames.get(name);
                if (target == null || role == Role.IGNORED) {
                    return;
                }
                // A function's own name belongs to the scope around the function.
                boolean ownName = parent.type.equals("function_definition") && tree.isField(n, "name");
                Scope scope = ownName ? parent.parent.scope : parent.scope;
                if (role == Role.BINDING || role == Role.GLOBAL) {
                    if (scope != null) {
                        (role == Role.BINDING ? target.locals : target.globals).put(scope.start(), scope.end());
                    }
                    return;
                }
                uses.add(new Use(target, role == Role.ATTRIBUTE, parent.inClassBody,
                        scope == null ? -1 : scope.start(), tree.startLine(n)));
            });
            privateNames.values().forEach(PrivateName::keepOutermostLocals);

            for (Use use : uses) {
                if (!use.attribute() && use.target().isLocalIn(use.scope())) {
                    continue;
                }
                // A linked declaration leaves its list, so each one is linked only once.
                if (use.attribute() || use.inClassBody()) {
                    link(use.target().members, use.line(), moduleEntity);
                }
                if (!use.attribute()) {
                    link(use.target().others, use.line(), moduleEntity);
                }
            }
        }

        private void link(List<Declaration> targets, int line, Entity moduleEntity) {
            targets.removeIf(target -> {
                if (target.contains(line)) {
                    return false;
                }
                out.relationship(Relationship.builder(RelationshipKind.REFERENCES, moduleEntity.id(), target.entity.id())
                        .status(ResolutionStatus.INFERRED).location(SourceLocation.of(file, line, line))
                        .attribute(EvidenceKeys.INFERRED, "true").build());
                return true;
            });
        }

        /** Emits {@code jobs._run} as an unresolved reference when {@code jobs} is an import. */
        private void externalReference(int n, Ancestor attribute, String name, Entity from,
                                       Set<String> emitted) {
            Ancestor parent = attribute.parent;
            if (parent != null && parent.type.equals("call") && tree.isField(attribute.node, "function")) {
                return; // already a CALLS edge
            }
            int object = tree.child(attribute.node, "object");
            String root = chainRoot(object);
            String module = root == null ? null : imports.get(root);
            if (module == null) {
                return;
            }
            name(attribute.node); // the limit applies to the whole reference
            String target = module + name(object).substring(root.length()) + "." + name;
            if (emitted.add(target)) {
                out.relationship(symbol(RelationshipKind.REFERENCES, from.id(), target, n).build());
            }
        }

        /**
         * The first name of {@code a.b.c}, or null when the chain starts with something else.
         * Every attribute of a chain asks for it. The result is kept for each link that was
         * followed, so a chain is followed once and the time stays linear.
         */
        private String chainRoot(int object) {
            List<Integer> followed = new ArrayList<>();
            int base = object;
            while (base != SyntaxTree.NONE && tree.type(base).equals("attribute") && !chainRoots.containsKey(base)) {
                followed.add(base);
                base = tree.child(base, "object");
            }
            String root = base == SyntaxTree.NONE ? null : tree.type(base).equals("identifier") ? name(base)
                    : chainRoots.get(base);
            followed.forEach(link -> chainRoots.put(link, root));
            return root;
        }

        private Relationship.Builder symbol(RelationshipKind kind, String fromId, String target, int at) {
            return Relationship.builder(kind, fromId, target)
                    .resolved(false).location(location(at))
                    .attribute(EvidenceKeys.TYPE_NAME, target)
                    .attribute(EvidenceKeys.SYMBOL_NAME, target);
        }

        /** What an identifier does at its position in the tree. */
        private Role role(int n, Ancestor ancestor) {
            int parent = ancestor.node;
            int grandparent = ancestor.parent == null ? SyntaxTree.NONE : ancestor.parent.node;
            return switch (ancestor.type) {
                case "function_definition", "class_definition", "default_parameter",
                     "typed_default_parameter", "named_expression" ->
                        tree.isField(n, "name") ? Role.BINDING : Role.NAME;
                case "parameters", "lambda_parameters", "typed_parameter", "list_splat_pattern",
                     "dictionary_splat_pattern", "pattern_list", "tuple_pattern", "list_pattern",
                     "as_pattern_target", "aliased_import" -> Role.BINDING;
                case "assignment", "augmented_assignment", "for_statement", "for_in_clause" ->
                        tree.isField(n, "left") ? Role.BINDING : Role.NAME;
                case "keyword_argument", "keyword_pattern" ->
                        tree.start(n) == tree.start(parent) ? Role.IGNORED : Role.NAME;
                case "global_statement", "nonlocal_statement" -> Role.GLOBAL;
                case "dotted_name" -> importRole(parent, grandparent);
                case "attribute" -> {
                    if (!tree.isField(n, "attribute")) {
                        yield Role.NAME;
                    }
                    yield grandparent != SyntaxTree.NONE && isTarget(parent, grandparent) ? Role.IGNORED : Role.ATTRIBUTE;
                }
                default -> Role.NAME;
            };
        }

        private Role importRole(int dottedName, int parent) {
            if (parent == SyntaxTree.NONE) {
                return Role.NAME;
            }
            return switch (tree.type(parent)) {
                case "import_from_statement" ->
                        tree.isField(dottedName, "module_name") ? Role.IGNORED : Role.BINDING;
                case "import_statement" -> Role.BINDING;
                case "aliased_import", "relative_import" -> Role.IGNORED;
                default -> Role.NAME;
            };
        }

        /** Whether the node is written to: {@code other._x = 1} does not use a method {@code _x}. */
        private boolean isTarget(int node, int parent) {
            return switch (tree.type(parent)) {
                case "assignment", "augmented_assignment", "for_statement", "for_in_clause" ->
                        tree.isField(node, "left");
                case "pattern_list", "tuple_pattern", "list_pattern", "list_splat_pattern",
                     "as_pattern_target" -> true;
                default -> false;
            };
        }

        /**
         * Visits everything outside function bodies. Declarations may sit in if/try blocks.
         * The pending nodes are kept on the heap: with recursion, one long expression
         * could overflow the stack and lose the whole file.
         */
        private void visit(Entity moduleEntity) {
            Deque<Step> pending = new ArrayDeque<>();
            pending.push(new Step(SyntaxTree.ROOT, moduleEntity, false, List.of()));
            while (!pending.isEmpty()) {
                Step step = pending.pop();
                int node = step.node();
                switch (tree.type(node)) {
                    case "class_definition" -> {
                        Entity type = visitClass(node, step.owner(), step.decorators());
                        int body = tree.child(node, "body");
                        if (type != null && body != SyntaxTree.NONE) {
                            pending.push(new Step(body, type, true, List.of()));
                        }
                    }
                    case "function_definition" ->
                            visitFunction(node, step.owner(), step.inClass(), step.decorators());
                    case "import_statement" -> visitImport(node);
                    case "import_from_statement" -> visitFromImport(node);
                    default -> {
                        if (tree.type(node).equals("call")) {
                            call(node, step.owner());
                        }
                        int[] children = tree.children(node);
                        List<String> decorators = tree.type(node).equals("decorated_definition")
                                ? decorators(children) : List.of();
                        for (int i = children.length - 1; i >= 0; i--) {
                            pending.push(new Step(children[i], step.owner(), step.inClass(), decorators));
                        }
                    }
                }
            }
        }

        /** Source text of each decorator without the {@code @}. */
        private List<String> decorators(int[] children) {
            List<String> names = new ArrayList<>();
            for (int child : children) {
                if (tree.type(child).equals("decorator")) {
                    Arrays.stream(tree.children(child)).filter(c -> !tree.type(c).equals("comment"))
                            .findFirst().ifPresent(c -> names.add(text(c)));
                }
            }
            return names;
        }

        private Entity visitClass(int node, Entity owner, List<String> decorators) {
            int nameNode = tree.child(node, "name");
            if (nameNode == SyntaxTree.NONE) {
                return null;
            }
            String name = name(nameNode);
            Entity type = Entity.builder(EntityKind.CLASS, name)
                    .qualifiedName(owner.qualifiedName() + "." + name).language(LANGUAGE)
                    .location(location(node))
                    .attribute(Entity.Attributes.VISIBILITY, visibility(name))
                    .attribute(Entity.Attributes.EXTERNALLY_EXPOSED, isPublic(name) || hasUnseenUsers(decorators))
                    .attribute(Entity.Attributes.LINES_OF_CODE, location(node).lineSpan())
                    .build();
            declare(type, owner, false);
            int bases = tree.child(node, "superclasses");
            for (int base : bases == SyntaxTree.NONE ? new int[0] : tree.children(bases)) {
                if (tree.type(base).equals("identifier") || tree.type(base).equals("attribute")) {
                    out.relationship(Relationship.builder(RelationshipKind.INHERITS, type.id(), name(base))
                            .resolved(false).location(location(base))
                            .attribute(EvidenceKeys.TYPE_NAME, name(base))
                            .attribute(EvidenceKeys.ABSOLUTE_NAME, absoluteName(base)).build());
                }
            }
            return type;
        }

        private void visitFunction(int node, Entity owner, boolean inClass, List<String> decorators) {
            int nameNode = tree.child(node, "name");
            if (nameNode == SyntaxTree.NONE) {
                return;
            }
            String name = name(nameNode);
            Entity function = Entity.builder(inClass ? EntityKind.METHOD : EntityKind.FUNCTION, name)
                    .qualifiedName(owner.qualifiedName() + "." + name).language(LANGUAGE)
                    .location(location(node))
                    .attribute(Entity.Attributes.VISIBILITY, visibility(name))
                    .attribute(Entity.Attributes.EXTERNALLY_EXPOSED, isPublic(name) || hasUnseenUsers(decorators))
                    .attribute(Entity.Attributes.LINES_OF_CODE, location(node).lineSpan())
                    .attribute(Entity.Attributes.CYCLOMATIC_COMPLEXITY, 1 + countDecisions(node))
                    .build();
            declare(function, owner, decorators.stream().anyMatch(Extraction::isOverload));
            for (int n = node + 1; n < tree.after(node); n++) {
                switch (tree.type(n)) {
                    case "call" -> call(n, function);
                    case "import_statement" -> visitImport(n);
                    case "import_from_statement" -> visitFromImport(n);
                    default -> { }
                }
            }
        }

        private void visitImport(int node) {
            for (int child : tree.children(node)) {
                importEdge(importedName(child), node, null);
            }
            forEachImport(node, imports::put);
        }

        /** Gives each name that {@code import a.b, c as d} defines, with the module that it stands for. */
        private void forEachImport(int node, BiConsumer<String, String> action) {
            for (int child : tree.children(node)) {
                String name = importedName(child);
                int alias = tree.child(child, "alias");
                String root = name.contains(".") ? name.substring(0, name.indexOf('.')) : name;
                action.accept(alias == SyntaxTree.NONE ? root : name(alias), alias == SyntaxTree.NONE ? root : name);
            }
        }

        private void visitFromImport(int node) {
            int moduleNode = tree.child(node, "module_name");
            if (moduleNode == SyntaxTree.NONE) {
                return;
            }
            boolean named = forEachFromImport(node, (local, target) -> {
                boolean passedOn = target.equals(meanings.ofModule(local));
                importEdge(target, node, passedOn ? local : null);
                imports.put(local, target);
            });
            if (!named) {
                importEdge(absolute(name(moduleNode)), node, null); // from x import *
            }
        }

        /** The same for {@code from a import b, c as d}. The result is false for {@code from a import *}. */
        private boolean forEachFromImport(int node, BiConsumer<String, String> action) {
            int moduleNode = tree.child(node, "module_name");
            if (moduleNode == SyntaxTree.NONE) {
                return true;
            }
            String from = absolute(name(moduleNode));
            boolean named = false;
            for (int child : tree.children(node)) {
                String type = tree.type(child);
                if (tree.start(child) != tree.start(moduleNode)
                        && (type.equals("dotted_name") || type.equals("aliased_import"))) {
                    String name = importedName(child);
                    int alias = tree.child(child, "alias");
                    action.accept(alias == SyntaxTree.NONE ? name : name(alias), from.isEmpty() ? name : from + "." + name);
                    named = true;
                }
            }
            return named;
        }

        private String importedName(int node) {
            return tree.type(node).equals("aliased_import") ? name(tree.child(node, "name")) : name(node);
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

        private void importEdge(String target, int at, String localName) {
            if (!target.isEmpty()) {
                out.relationship(symbol(RelationshipKind.IMPORTS, fileEntity.id(), target, at)
                        .attribute(EvidenceKeys.LOCAL_NAME, localName).build());
            }
        }

        private void call(int node, Entity caller) {
            int target = tree.child(node, "function");
            int nameNode = target == SyntaxTree.NONE || !tree.type(target).equals("attribute")
                    ? target : tree.child(target, "attribute");
            if (nameNode == SyntaxTree.NONE || !tree.type(nameNode).equals("identifier")) {
                return; // a computed target, such as handlers[key]()
            }
            out.relationship(Relationship.builder(RelationshipKind.CALLS, caller.id(), name(nameNode))
                    .resolved(false).location(location(node))
                    .attribute(EvidenceKeys.CALL_NAME, name(nameNode))
                    .attribute(EvidenceKeys.ABSOLUTE_NAME, absoluteName(target)).build());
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
            existing.addSite(entity);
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

        private int countDecisions(int node) {
            int count = 0;
            for (int n = node + 1; n < tree.after(node); n++) {
                if (DECISIONS.contains(tree.type(n))) {
                    count++;
                }
            }
            return count;
        }

        /** The copied tree does not know which nodes are missing, so this asks the library. */
        private int firstErrorLine() {
            try (TSTreeCursor cursor = new TSTreeCursor(nativeRoot)) {
                for (int depth = 0; ; ) {
                    if (cursor.gotoFirstChild()) {
                        depth++;
                    } else {
                        while (depth > 0 && !cursor.gotoNextSibling()) {
                            cursor.gotoParent();
                            depth--;
                        }
                        if (depth == 0) {
                            return 0;
                        }
                    }
                    TSNode node = cursor.currentNode();
                    if (node.isError() || node.isMissing()) {
                        return node.getStartPoint().getRow() + 1;
                    }
                }
            }
        }

        /** Text of a name. A name is stored in many facts, so its length has a limit. */
        private String name(int node) {
            if (tree.length(node) > MAX_NAME) {
                throw new FileLimitException("Line " + tree.startLine(node)
                        + " has a name or reference that is longer than " + MAX_NAME + " bytes");
            }
            return text(node);
        }

        /** Visits descendants in source order, each with the node around it. */
        private void walk(NodeAction action) {
            Ancestor parent = new Ancestor(tree, SyntaxTree.ROOT, null);
            for (int n = SyntaxTree.ROOT + 1; n < tree.after(SyntaxTree.ROOT); n++) {
                while (n >= tree.after(parent.node)) {
                    parent = parent.parent;
                }
                action.accept(n, parent);
                if (tree.after(n) > n + 1) {
                    parent = new Ancestor(tree, n, parent);
                }
            }
        }

        private String text(int node) {
            return new String(utf8, tree.start(node), tree.length(node), StandardCharsets.UTF_8);
        }

        private SourceLocation location(int node) {
            return SourceLocation.of(file, tree.startLine(node), tree.endLine(node));
        }
    }

    /** One pending node of the walk outside function bodies. */
    private record Step(int node, Entity owner, boolean inClass, List<String> decorators) {
    }

    /** A mention of a private name. The scope is the start of the innermost scope, or -1. */
    private record Use(PrivateName target, boolean attribute, boolean inClassBody, int scope, int line) {
    }

    /** A node that hides outer names, as byte offsets. */
    private record Scope(int start, int end) {
    }

    /**
     * What each name of a file can stand for. A name has a certain meaning at a place only when
     * everything that can give it a value there agrees. A local variable, a parameter or a second
     * import with another target therefore makes the name uncertain, but only where Python sees it.
     */
    private static final class Meanings {
        private static final int MOST_TARGETS = 8;
        private static final Scope FILE = new Scope(-1, Integer.MAX_VALUE);

        /** For each name, its targets and the places where each one is visible. "" is an unknown value. */
        private final Map<String, Map<String, TreeMap<Integer, Integer>>> all = new HashMap<>();
        private boolean hidden;

        void hideAll() {
            hidden = true;
        }

        /** @param target the full name, or null for a value that only the running program knows */
        void add(String name, String target, Scope scope) {
            Map<String, TreeMap<Integer, Integer>> targets = all.computeIfAbsent(name, k -> new HashMap<>());
            boolean tooMany = targets.size() >= MOST_TARGETS;
            Scope at = scope == null || tooMany ? FILE : scope;
            TreeMap<Integer, Integer> places = targets.computeIfAbsent(target == null || tooMany ? "" : target,
                    k -> new TreeMap<>());
            // Scopes are nested or apart. One inside another adds nothing, so a lookup needs one place only.
            Map.Entry<Integer, Integer> before = places.floorEntry(at.start());
            if (before == null || before.getValue() < at.end()) {
                places.subMap(at.start(), true, at.end(), true).clear();
                places.put(at.start(), at.end());
            }
        }

        /** The full name that a name stands for at a place, or null when it is not certain. */
        String of(String name, int at) {
            String found = null;
            for (Map.Entry<String, TreeMap<Integer, Integer>> target : all.getOrDefault(name, Map.of()).entrySet()) {
                Map.Entry<Integer, Integer> place = target.getValue().floorEntry(at);
                if (place != null && at < place.getValue()) {
                    if (found != null) {
                        return null;
                    }
                    found = target.getKey();
                }
            }
            return hidden || found == null || found.isEmpty() ? null : found;
        }

        /** The full name that other files reach through a name of this module, or null. */
        String ofModule(String name) {
            return of(name, FILE.start());
        }
    }

    /** The declarations with one private name, and the scopes that hide them. */
    private static final class PrivateName {
        private final List<Declaration> members = new ArrayList<>();
        private final List<Declaration> others = new ArrayList<>();
        /** Start and end of each scope that assigns the name, or declares it as global. */
        private final TreeMap<Integer, Integer> locals = new TreeMap<>();
        private final Map<Integer, Integer> globals = new HashMap<>();

        void add(Declaration d) {
            (d.member ? members : others).add(d);
        }

        /** An inner scope adds nothing to the scope around it. Without inner scopes, one lookup is enough. */
        void keepOutermostLocals() {
            locals.keySet().removeAll(globals.keySet());
            int[] end = {-1};
            locals.entrySet().removeIf(scope -> {
                if (scope.getKey() < end[0]) {
                    return true;
                }
                end[0] = scope.getValue();
                return false;
            });
        }

        boolean isLocalIn(int scope) {
            Map.Entry<Integer, Integer> nearest = locals.floorEntry(scope);
            return nearest != null && scope < nearest.getValue();
        }
    }

    private interface NodeAction {
        void accept(int node, Ancestor parent);
    }

    private enum Role { NAME, ATTRIBUTE, BINDING, GLOBAL, IGNORED }

    /** One entity and every place in the file that declares it. */
    private static final class Declaration {
        private Entity entity;
        private boolean stub;
        private final boolean member;
        /** First and last line of each place. The places do not overlap. */
        private final TreeMap<Integer, Integer> sites = new TreeMap<>();

        Declaration(Entity entity, boolean stub, boolean member) {
            this.entity = entity;
            this.stub = stub;
            this.member = member;
            addSite(entity);
        }

        void addSite(Entity site) {
            SourceLocation at = site.location().orElseThrow();
            sites.merge(at.startLine(), at.endLine(), Math::max);
        }

        boolean contains(int line) {
            Map.Entry<Integer, Integer> nearest = sites.floorEntry(line);
            return nearest != null && line <= nearest.getValue();
        }
    }

    /** A node around the current one. What a node needs to know about all of them is kept in the nearest one. */
    private static final class Ancestor {
        private final int node;
        private final String type;
        private final Ancestor parent;
        private final Scope scope;
        private final boolean inClassBody;
        /** The class that a name here belongs to, or null outside a class body. */
        private final Scope classBody;

        Ancestor(SyntaxTree tree, int node, Ancestor parent) {
            this.node = node;
            this.type = tree.type(node);
            this.parent = parent;
            this.scope = SCOPES.contains(type) ? new Scope(tree.start(node), tree.end(node))
                    : parent == null ? null : parent.scope;
            this.classBody = switch (type) {
                case "class_definition" -> new Scope(tree.start(node), tree.end(node));
                case "function_definition", "lambda" -> null;
                default -> parent == null ? null : parent.classBody;
            };
            this.inClassBody = classBody != null;
        }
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
