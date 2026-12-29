package com.codeatlas.parser.api;

import com.codeatlas.model.Entity;
import com.codeatlas.model.Relationship;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The output of parsing one file: the entities and relationships extracted from it,
 * plus any issues encountered.
 *
 * <p>This replaces the spec's stateful {@code extractEntities()/extractRelationships()}
 * pair with a single immutable value, so parsers are stateless and safe to run in
 * parallel across a large repository.
 */
public final class ParseResult {

    private final String relativePath;
    private final String parserId;
    private final List<Entity> entities;
    private final List<Relationship> relationships;
    private final List<ParseIssue> issues;
    private final long storedText;

    private ParseResult(Builder b) {
        this.relativePath = b.relativePath;
        this.parserId = b.parserId;
        this.entities = List.copyOf(b.entities);
        this.relationships = List.copyOf(b.relationships);
        this.issues = List.copyOf(b.issues);
        this.storedText = b.limit == null ? b.storedText : 0;
    }

    public String relativePath() {
        return relativePath;
    }

    public String parserId() {
        return parserId;
    }

    public List<Entity> entities() {
        return entities;
    }

    public List<Relationship> relationships() {
        return relationships;
    }

    public List<ParseIssue> issues() {
        return issues;
    }

    /** The size of all facts in characters, counted as for {@link Builder#MAX_STORED_TEXT}. */
    public long storedText() {
        return storedText;
    }

    public boolean hasErrors() {
        return issues.stream().anyMatch(i -> i.severity() == ParseIssue.Severity.ERROR);
    }

    public static Builder builder(String parserId, String relativePath) {
        return new Builder(parserId, relativePath);
    }

    /** An empty result, e.g. when a file could not be parsed at all. */
    public static ParseResult empty(String parserId, String relativePath) {
        return new Builder(parserId, relativePath).build();
    }

    /**
     * Collects the facts of one file and applies the same limits to every parser. The
     * first fact over a limit throws {@link FileLimitException}. A parser does not have
     * to handle it: from then on the result holds no facts, only an error with the reason.
     */
    public static final class Builder {

        /** The longest accepted name of an entity or of a reference to one, in characters. */
        public static final int MAX_NAME = 1_000;

        /** The longest accepted text of one id or attribute. The index cannot store much longer texts. */
        public static final int MAX_VALUE = 500_000;

        /**
         * The most text that the facts of one file may hold, in characters. Each fact repeats
         * names from the file, so a small file could otherwise fill the memory.
         */
        public static final int MAX_STORED_TEXT = 32_000_000;

        /** Added for each fact, because many short facts also use memory. */
        private static final int FACT_OVERHEAD = 200;

        private final String parserId;
        private final String relativePath;
        private final List<Entity> entities = new ArrayList<>();
        private final List<Relationship> relationships = new ArrayList<>();
        private final List<ParseIssue> issues = new ArrayList<>();
        private long storedText;
        private String limit;

        private Builder(String parserId, String relativePath) {
            this.parserId = parserId;
            this.relativePath = relativePath;
        }

        public Builder entity(Entity entity) {
            checkName(entity.name());
            store(entity.attributes(), entity.id(), entity.name(), entity.qualifiedName());
            if (limit == null) {
                entities.add(entity);
            }
            return this;
        }

        public Builder entities(List<Entity> toAdd) {
            toAdd.forEach(this::entity);
            return this;
        }

        public Builder relationship(Relationship relationship) {
            if (!relationship.resolved()) {
                checkName(relationship.toId());
            }
            store(relationship.attributes(), relationship.fromId(), relationship.toId());
            if (limit == null) {
                relationships.add(relationship);
            }
            return this;
        }

        public Builder relationships(List<Relationship> toAdd) {
            toAdd.forEach(this::relationship);
            return this;
        }

        public Builder issue(ParseIssue issue) {
            issues.add(issue);
            return this;
        }

        public ParseResult build() {
            return new ParseResult(this);
        }

        private void checkName(String name) {
            if (name.length() > MAX_NAME) {
                stop("The file has a name or reference that is longer than " + MAX_NAME + " characters");
            }
        }

        private void store(Map<String, String> attributes, String... texts) {
            storedText += FACT_OVERHEAD;
            for (String text : texts) {
                count(text);
            }
            attributes.values().forEach(this::count);
            if (storedText > MAX_STORED_TEXT) {
                stop("The facts of this file need more than " + MAX_STORED_TEXT + " characters of text");
            }
        }

        private void count(String text) {
            if (text.length() > MAX_VALUE) {
                stop("The file has a text that is longer than " + MAX_VALUE + " characters");
            }
            storedText += text.length();
        }

        private void stop(String reason) {
            if (limit == null) {
                limit = reason;
                entities.clear();
                relationships.clear();
                issues.add(0, ParseIssue.error(reason, 0));
                throw new FileLimitException(reason);
            }
        }
    }
}
