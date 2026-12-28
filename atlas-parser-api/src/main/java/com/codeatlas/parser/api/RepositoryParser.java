package com.codeatlas.parser.api;

import java.util.Optional;

/**
 * The extension point of the whole platform. Every language, configuration format
 * and proprietary file type is supported by an implementation of this interface.
 *
 * <p>Implementations are discovered at runtime via {@link java.util.ServiceLoader},
 * so a new parser is added simply by dropping a jar on the classpath that declares
 * a {@code META-INF/services/com.codeatlas.parser.api.RepositoryParser} entry &mdash;
 * no core code changes, no rebuild of the platform.
 *
 * <p>Contract:
 * <ul>
 *   <li>Implementations must be stateless and thread-safe; the pipeline calls
 *       {@link #parse} concurrently across files.</li>
 *   <li>{@link #parse} must never throw for malformed input &mdash; it records
 *       {@link ParseIssue}s and returns whatever it could extract.</li>
 *   <li>Every produced {@link com.codeatlas.model.Entity} must carry a source
 *       location so findings stay traceable.</li>
 * </ul>
 */
public interface RepositoryParser {

    /** Stable identifier, e.g. {@code "java"}, {@code "ada"}, {@code "sql"}. */
    String languageId();

    /** Human-readable name for reports, e.g. {@code "Java (JavaParser)"}. */
    String displayName();

    /**
     * Version of this parser's extraction logic. Cached parse results are keyed by
     * (content hash, parser id, parser version), so bump this whenever extraction
     * changes — otherwise stale cached facts may be reused on unchanged files.
     */
    default String parserVersion() {
        return "1";
    }

    /**
     * Whether this parser can handle the given file. Typically an extension check,
     * but may inspect content for ambiguous formats.
     *
     * <p>Must not rely on {@link ParseRequest#content()}: the pipeline probes
     * parsers with an empty-content request to decide cache reuse before reading
     * the file.
     */
    boolean supports(ParseRequest request);

    /**
     * Rejects a file from its path and size alone, before the pipeline reads it into
     * memory. The returned result must contain an error that gives the reason. Files
     * that this parser accepts give an empty result.
     *
     * @param request   the file, with empty content
     * @param sizeBytes the size of the file
     */
    default Optional<ParseResult> refuse(ParseRequest request, long sizeBytes) {
        return Optional.empty();
    }

    /**
     * The most memory, in bytes, that parsing a file of this size can need. The pipeline
     * uses it to find the files that it must parse one at a time. Zero means that the
     * parser gives no estimate, and that its files are parsed in parallel.
     */
    default long maxMemory(long sizeBytes) {
        return 0;
    }

    /**
     * The memory, in bytes, that parsing this file will need. The pipeline asks only for
     * files that are large according to {@link #maxMemory(long)}, and does not parse a
     * file that needs more than there is.
     */
    default long estimateMemory(ParseRequest request) {
        return maxMemory(request.content().length());
    }

    /**
     * Parses one file into entities and relationships. Must be side-effect free and
     * must not throw for malformed input.
     */
    ParseResult parse(ParseRequest request);
}
