package com.codeatlas.model;

/**
 * Well-known relationship attribute keys that carry a lineage edge's evidence
 * metadata. Defined once so parsers, analyzers and reporting agree on spelling.
 *
 * <p>Every lineage edge carries: which rule produced it (and the rule version),
 * which component ran the rule (and its version), a rule-derived confidence in
 * [0,1], and whether the edge is inferred rather than resolved. The edge's
 * {@link Relationship#status()} and optional {@link Relationship#location()}
 * complete the evidence.
 */
public final class EvidenceKeys {

    /** Stable rule identifier, e.g. {@code ATLAS-LINEAGE-ENDPOINT-001}. */
    public static final String RULE_ID = "ruleId";
    /** Version of the rule's logic. */
    public static final String RULE_VERSION = "ruleVersion";
    /** Component that produced the edge, e.g. {@code java/1.1.0} or {@code lineage-analyzer/1.0.0}. */
    public static final String ANALYZER_ID = "analyzerId";
    /** Rule-derived confidence in [0,1], rendered with two decimals. */
    public static final String CONFIDENCE = "confidence";
    /** "true" when the edge is a convention/naming inference, not a resolved fact. */
    public static final String INFERRED = "inferred";
    /** "true" when several candidates exist and none could be chosen safely. */
    public static final String AMBIGUOUS = "ambiguous";

    // Parser-supplied call metadata (consumed by the lineage analyzer).
    public static final String CALL_NAME = "callName";
    public static final String ARG_COUNT = "argCount";
    public static final String RECEIVER_NAME = "receiverName";
    public static final String TYPE_NAME = "typeName";
    /**
     * Qualified name that may denote a function as well as a type, set by parsers for
     * languages where both can be imported. The linker matches it by its full name,
     * with or without a {@code src} source root in front.
     */
    public static final String SYMBOL_NAME = "symbolName";
    /** Full dotted call target as written, e.g. {@code Telemetry.Send} (Ada). */
    public static final String QUALIFIED_CALL_NAME = "qualifiedCallName";

    /**
     * The full dotted name that a call or a base class stands for, such as {@code click.Option}
     * for {@code c.Option} after {@code import click as c}. A parser sets it only when the file
     * gives the name one meaning, so a missing value means "not certain".
     */
    public static final String ABSOLUTE_NAME = "absoluteName";

    /**
     * The names that a file uses without a call, for example in a type hint. The link between the
     * file and its module has them, one on each line: form, stable id of the user, full name and
     * line numbers, with a tab between them. The forms are {@code hint}, {@code check},
     * {@code decorator}, {@code subclass} (of a class inside a function) and {@code name}.
     */
    public static final String NAMES_IN_FILE = "namesInFile";

    /**
     * The name that an import gives to its target in the importing module. Other files can then
     * reach the target through that module. A parser sets it only when nothing else in the
     * module has the same name.
     */
    public static final String LOCAL_NAME = "localName";

    /** {@code use} on an import that comes from an Ada {@code use} clause and not a {@code with} clause. */
    public static final String CLAUSE = "clause";
    /** Set when {@code X} in the Ada call {@code X.Name} is a variable or parameter, so no package. */
    public static final String QUALIFIER_IS_OBJECT = "qualifierIsObject";

    // Parser-supplied package-state candidates (consumed by the Ada lineage analyzer).
    /** Assignment/reference target as written, e.g. {@code Current_Route} or {@code Pkg.Var}. */
    public static final String STATE_NAME = "stateName";
    /** Qualified name of the package enclosing the referencing statement. */
    public static final String ENCLOSING_PACKAGE = "enclosingPackage";

    private EvidenceKeys() {
    }
}
