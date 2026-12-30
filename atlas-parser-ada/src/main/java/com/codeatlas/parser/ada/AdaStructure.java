package com.codeatlas.parser.ada;

import com.codeatlas.model.EntityKind;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Finds where each package, subprogram, task and protected object of a file starts and ends.
 *
 * <p>One line is not enough to know this. {@code procedure Free is} opens a body, but not when
 * the next line continues with {@code new Ada.Unchecked_Deallocation}. The word {@code is} can
 * be many lines below the name, and an expression function has no {@code end}. So this class
 * reads the whole file token by token. It counts what is open in the same way as a compiler:
 * each {@code begin} without a unit, and each unit with a body, has one {@code end}.
 *
 * <p>In a file with errors, the name after {@code end} closes everything inside the unit with
 * that name. An {@code end} with a name that is not open closes nothing.
 */
final class AdaStructure {

    /** What a unit is made of. Only the first three contain other code. */
    enum Form { BODY, EXPRESSION, SCOPE, NULL_PROCEDURE, INSTANCE, RENAMING, STUB, DECLARATION }

    /** One declaration or body. Positions are offsets in the text, and the end is after the last character. */
    static final class Unit {
        /** Null for the body of an entry, which is no entity. */
        final EntityKind kind;
        /** As in the file. A child unit has a name with dots. */
        String name = "";
        /** The word {@code body} is there. Never set for a subprogram. */
        boolean isBody;
        Form form = Form.DECLARATION;
        /** The unit that {@code separate (Name)} names, or null. */
        String separateFrom;
        /** What an instance is made from, or what a renaming stands for. */
        String target;
        final int start;
        final int startLine;
        /** After {@code is}, or after the semicolon when there is no content. */
        int headerEnd;
        /** The position of the word {@code begin}, or a very large number. */
        int begin = Integer.MAX_VALUE;
        int end;
        int endLine;
        int complexity = 1;
        private Unit(EntityKind kind, int start, int startLine) {
            this.kind = kind;
            this.start = start;
            this.startLine = startLine;
        }

        boolean isSubprogram() {
            return kind == EntityKind.PROCEDURE || kind == EntityKind.FUNCTION;
        }

        boolean hasContent() {
            return form == Form.BODY || form == Form.EXPRESSION || form == Form.SCOPE;
        }
    }

    /** A part of the text. */
    record Range(int start, int end) {
    }

    /** A name in a {@code with} clause before a library unit. */
    record WithClause(String name, int line) {
    }

    /** A name in a {@code use} clause, which can be in every declarative part. */
    record UseClause(String name, int line, int position) {
    }

    /** Something that needs an {@code end}: a unit, or a block when the unit is null. */
    private static final class Open {
        final Unit unit;
        final String name;
        /** The subprogram that gets the decisions in this part, or null. */
        final Unit counted;
        boolean begun;

        Open(Unit unit, String name, Unit counted, boolean begun) {
            this.unit = unit;
            this.counted = counted;
            this.name = name.toLowerCase(Locale.ROOT);
            this.begun = begun;
        }
    }

    /** {@code end if;} and the like close a statement or a record, never a unit. */
    private static final Set<String> STATEMENT_ENDS = Set.of("if", "loop", "case", "record", "select", "return", "do");
    private static final Set<String> BEFORE_USE = Set.of("", ";", "is", "private", "declare", "generic");
    /** These words cannot be in the header of a unit. There, they show that the file has an error. */
    private static final Set<String> NOT_IN_HEADER = Set.of("procedure", "function", "package", "end", "pragma",
            "subtype", "generic", "accept", "declare");

    private final List<Unit> units = new ArrayList<>();
    private final List<WithClause> withClauses = new ArrayList<>();
    private final List<UseClause> useClauses = new ArrayList<>();
    private final List<Range> hidden = new ArrayList<>();
    private final BitSet linesInParentheses = new BitSet();

    private final AdaTokens token;
    private final Deque<Open> open = new ArrayDeque<>();
    private final Map<String, Integer> openNames = new HashMap<>();
    private String previous = "";
    private String beforePrevious = "";
    private int depth;
    private int lastLine;
    private int recordStart = -1;
    private boolean inGenericPart;
    private String separateFrom;
    /** The current token still has to be read, because a header stopped in front of it. */
    private boolean again;

    private AdaStructure(String text, int lines) {
        this.token = new AdaTokens(text);
        while (next()) {
            read();
        }
        while (!open.isEmpty()) {
            close(open.pop(), text.length(), lines);
        }
    }

    static AdaStructure of(String text, int lines) {
        return new AdaStructure(text, lines);
    }

    /** In the order of the file, so a unit comes before the units inside it. */
    List<Unit> units() {
        return units;
    }

    List<WithClause> withClauses() {
        return withClauses;
    }

    List<UseClause> useClauses() {
        return useClauses;
    }

    /** Parts that hold no statement and no declaration of a unit: headers, record components, formal units. */
    List<Range> hidden() {
        return hidden;
    }

    /** Whether the line starts inside parentheses, so {@code Name : Type} there is a parameter. */
    boolean startsInParentheses(int line) {
        return linesInParentheses.get(line);
    }

    // ---- tokens ----

    private boolean next() {
        if (again) {
            again = false;
            return token.kind() != AdaTokens.Kind.END;
        }
        beforePrevious = previous;
        previous = token.word();
        token.advance();
        if (depth > 0 && token.line() > lastLine) {
            linesInParentheses.set(lastLine + 1, token.line() + 1);
        }
        lastLine = token.line();
        if (token.kind() == AdaTokens.Kind.OTHER) {
            if (token.is("(") || token.is("[")) {
                depth++;
            } else if ((token.is(")") || token.is("]")) && depth > 0) {
                depth--;
            }
        }
        return token.kind() != AdaTokens.Kind.END;
    }

    private void read() {
        if (token.kind() != AdaTokens.Kind.WORD) {
            if (depth == 0 && token.is(";") && !open.isEmpty() && isExpression(open.peek())) {
                pop(token.end(), token.line());
            }
            return;
        }
        if (countDecision()) {
            return;
        }
        String word = token.word();
        switch (word) {
            case "procedure", "function" -> {
                if (!isAccessType()) {
                    subprogram(word.equals("function") ? EntityKind.FUNCTION : EntityKind.PROCEDURE);
                }
            }
            case "package" -> packageUnit();
            case "end" -> end();
            default -> {
                if (depth == 0) {
                    readOutsideParentheses(word);
                }
            }
        }
    }

    private void readOutsideParentheses(String word) {
        switch (word) {
            case "task" -> taskOrProtected(EntityKind.TASK);
            case "protected" -> taskOrProtected(EntityKind.PROTECTED_TYPE);
            case "entry" -> entry();
            case "accept" -> accept();
            case "declare" -> push(new Open(null, label(), counted(), false));
            case "begin" -> begin();
            case "generic" -> inGenericPart = true;
            case "separate" -> separate();
            case "with" -> withClause();
            case "use" -> useClause();
            case "record" -> {
                if (recordStart < 0 && !previous.equals("null")) {
                    recordStart = token.end();
                }
            }
            default -> {
            }
        }
    }

    /** Counts what gives the code one more path. Components of a record have no paths. */
    private boolean countDecision() {
        boolean decision = switch (token.word()) {
            case "if", "elsif", "when", "loop" -> !previous.equals("end");
            case "then" -> previous.equals("and");
            case "else" -> previous.equals("or");
            default -> false;
        };
        if (decision && recordStart < 0) {
            Unit counted = counted();
            if (counted != null) {
                counted.complexity++;
            }
        }
        return decision;
    }

    private Unit counted() {
        return open.isEmpty() ? null : open.peek().counted;
    }

    /** {@code access procedure (X : T)} is a type and has no name. */
    private boolean isAccessType() {
        return previous.equals("access") || previous.equals("protected") && beforePrevious.equals("access");
    }

    // ---- units ----

    private void subprogram(EntityKind kind) {
        Unit unit = start(kind);
        next();
        if (token.kind() == AdaTokens.Kind.STRING) {
            unit.name = token.text();
            next();
        } else {
            unit.name = readName();
        }
        if (!readHeader(unit)) {
            return;
        }
        switch (token.peek()) {
            case "new" -> instance(unit);
            case "separate" -> toSemicolon(unit, Form.STUB);
            case "abstract", "<" -> toSemicolon(unit, Form.DECLARATION);
            case "null" -> toSemicolon(unit, Form.NULL_PROCEDURE);
            case "(", "[" -> {
                unit.begin = token.end();
                openUnit(unit, Form.EXPRESSION);
            }
            default -> openUnit(unit, Form.BODY);
        }
    }

    private void packageUnit() {
        Unit unit = start(EntityKind.PACKAGE);
        next();
        readBodyWord(unit);
        unit.name = readName();
        if (readHeader(unit)) {
            switch (token.peek()) {
                case "new" -> instance(unit);
                case "separate" -> toSemicolon(unit, Form.STUB);
                default -> openUnit(unit, Form.SCOPE);
            }
        }
    }

    private void taskOrProtected(EntityKind kind) {
        String following = token.peek();
        if (isAccessType() || previous.equals("access") || !following.equals("type") && !following.equals("body")
                && (following.isEmpty() || AdaLanguageParser.KEYWORDS.contains(following)
                || !Character.isLetter(following.charAt(0)))) {
            return; // "task interface", "access protected procedure"
        }
        Unit unit = start(kind);
        next();
        readBodyWord(unit);
        if (token.is("type")) {
            next();
        }
        unit.name = readName();
        if (readHeader(unit)) {
            if (token.peek().equals("separate")) {
                toSemicolon(unit, Form.STUB);
            } else {
                openUnit(unit, Form.SCOPE);
            }
        }
    }

    /** The body of an entry has an {@code end}, but Code Atlas has no entity for it. */
    private void entry() {
        Unit unit = new Unit(null, token.start(), token.line());
        next();
        unit.name = readName();
        if (toWord("is")) {
            unit.headerEnd = token.end();
            push(new Open(unit, unit.name, null, false));
        }
        hidden.add(new Range(unit.start, token.end()));
    }

    private void accept() {
        next();
        String name = readName();
        if (toWord("do")) {
            push(new Open(null, name, counted(), true));
        }
    }

    private Unit start(EntityKind kind) {
        if (previous.equals("with")) {
            depth = 0;
            return new Unit(kind, token.start(), token.line()); // a formal unit of a generic: not declared here
        }
        depth = 0; // only a file with errors has a unit inside parentheses
        endRecord(token.start());
        while (!open.isEmpty() && isExpression(open.peek())) {
            pop(token.start(), token.line());
        }
        Unit unit = new Unit(kind, token.start(), token.line());
        unit.separateFrom = separateFrom;
        separateFrom = null;
        inGenericPart = false;
        units.add(unit);
        return unit;
    }

    private boolean isDeclared(Unit unit) {
        return !units.isEmpty() && units.get(units.size() - 1) == unit;
    }

    private void readBodyWord(Unit unit) {
        if (token.is("body")) {
            unit.isBody = true;
            next();
        }
    }

    /** Reads a name such as {@code Parent.Child}. The token after it is then the current one. */
    private String readName() {
        StringBuilder name = new StringBuilder();
        while (token.kind() == AdaTokens.Kind.WORD && !AdaLanguageParser.KEYWORDS.contains(token.word())) {
            name.append(token.text());
            next();
            if (!token.is(".")) {
                break;
            }
            next();
            if (token.kind() == AdaTokens.Kind.STRING) {
                name.append('.').append(token.text()); // an operator of a package
                next();
                break;
            }
            if (token.kind() == AdaTokens.Kind.WORD && !AdaLanguageParser.KEYWORDS.contains(token.word())) {
                name.append('.');
            }
        }
        return name.toString();
    }

    /**
     * Goes to the end of the header.
     *
     * @return whether the current token is now {@code is}. Otherwise the unit is complete.
     */
    private boolean readHeader(Unit unit) {
        boolean is = false;
        while (true) {
            if (depth == 0 && token.is("renames")) {
                unit.form = Form.RENAMING;
                next();
                unit.target = readName();
                continue;
            }
            if (isHeaderEnd()) {
                finish(unit);
                break;
            }
            if (depth == 0 && token.is("is")) {
                is = true;
                break;
            }
            next();
        }
        if (is && !isDeclared(unit)) {
            toSemicolon(unit, Form.DECLARATION);
            return false;
        }
        return is;
    }

    /** At the semicolon, the end of the file, or a word that belongs to the next declaration. */
    private boolean isHeaderEnd() {
        return token.kind() == AdaTokens.Kind.END || depth == 0 && token.is(";")
                || token.kind() == AdaTokens.Kind.WORD && NOT_IN_HEADER.contains(token.word())
                && !isAccessType() && !(token.is("declare") && depth > 0);
    }

    /** Goes to this word outside parentheses, or to the end of the header. */
    private boolean toWord(String word) {
        while (!isHeaderEnd()) {
            if (depth == 0 && token.is(word)) {
                return true;
            }
            next();
        }
        readAgainIfUnexpected();
        return false;
    }

    private void instance(Unit unit) {
        next(); // new
        next();
        unit.target = readName();
        toSemicolon(unit, Form.INSTANCE);
    }

    private void toSemicolon(Unit unit, Form form) {
        unit.form = form;
        while (!isHeaderEnd()) {
            next();
        }
        finish(unit);
    }

    /** The unit has no content and ends here. */
    private void finish(Unit unit) {
        boolean semicolon = token.is(";");
        unit.end = semicolon ? token.end() : token.start();
        unit.endLine = semicolon ? token.line() : Math.max(unit.startLine, token.line() - 1);
        unit.headerEnd = unit.end;
        hidden.add(new Range(unit.start, unit.end));
        readAgainIfUnexpected();
    }

    private void readAgainIfUnexpected() {
        if (!token.is(";")) {
            depth = 0;
            again = true;
        }
    }

    private void openUnit(Unit unit, Form form) {
        unit.form = form;
        unit.headerEnd = token.end();
        hidden.add(new Range(unit.start, unit.headerEnd));
        // The code of a local package runs when its subprogram runs. A task runs on its own.
        Unit counted = unit.isSubprogram() ? unit : unit.kind == EntityKind.PACKAGE ? counted() : null;
        push(new Open(unit, unit.name, counted, form == Form.EXPRESSION));
    }

    // ---- begin and end ----

    private void begin() {
        Open top = open.peek();
        if (top == null || top.begun) {
            push(new Open(null, label(), counted(), true));
            return;
        }
        top.begun = true;
        if (top.unit != null) {
            top.unit.begin = token.start();
        }
    }

    /** The name in front of {@code Name : declare}, or nothing. */
    private String label() {
        return previous.equals(":") ? beforePrevious : "";
    }

    private void end() {
        depth = 0;
        while (!open.isEmpty() && isExpression(open.peek())) {
            pop(token.start(), token.line());
        }
        String following = token.peek();
        if (STATEMENT_ENDS.contains(following)) {
            next();
            if (following.equals("record")) {
                endRecord(token.end());
            }
            return;
        }
        int end = token.end();
        int line = token.line();
        next();
        String name = "";
        if (token.kind() == AdaTokens.Kind.STRING) {
            name = token.word();
            end = token.end();
            line = token.line();
            next();
        } else if (token.kind() == AdaTokens.Kind.WORD) {
            name = readName().toLowerCase(Locale.ROOT);
        }
        if (token.is(";")) {
            end = token.end();
            line = token.line();
        } else {
            again = true;
        }
        if (open.isEmpty() || !name.isEmpty() && !openNames.containsKey(name)) {
            return;
        }
        // Without a name it is the end of the last thing that is open. With a name, everything
        // in it that is still open has no end of its own.
        while (!name.isEmpty() && !open.peek().name.equals(name)) {
            pop(end, line);
        }
        pop(end, line);
    }

    private void endRecord(int position) {
        if (recordStart >= 0) {
            hidden.add(new Range(recordStart, position));
            recordStart = -1;
        }
    }

    private void push(Open opened) {
        open.push(opened);
        openNames.merge(opened.name, 1, Integer::sum);
    }

    private void pop(int end, int line) {
        Open closed = open.pop();
        openNames.computeIfPresent(closed.name, (name, count) -> count == 1 ? null : count - 1);
        close(closed, end, line);
    }

    private static void close(Open closed, int end, int line) {
        if (closed.unit != null) {
            closed.unit.end = end;
            closed.unit.endLine = line;
        }
    }

    private static boolean isExpression(Open top) {
        return top.unit != null && top.unit.form == Form.EXPRESSION;
    }

    // ---- context ----

    private void separate() {
        if (token.peek().equals("(")) {
            next();
            next();
            separateFrom = readName();
        }
    }

    /** A clause before a library unit. Everywhere else, {@code with} begins an aspect or a formal unit. */
    private void withClause() {
        boolean first = previous.isEmpty() || previous.equals(";");
        if (!open.isEmpty() || inGenericPart || !first && !previous.equals("private") && !previous.equals("limited")) {
            return;
        }
        int start = token.start();
        do {
            next();
            int line = token.line();
            String name = readName();
            if (!name.isEmpty()) {
                withClauses.add(new WithClause(name, line));
            }
        } while (token.is(","));
        hidden.add(new Range(start, token.is(";") ? token.end() : token.start()));
        again = !token.is(";");
    }

    /** {@code use type T;} names a type, and {@code for T use (...);} is another clause. */
    private void useClause() {
        String following = token.peek();
        if (!BEFORE_USE.contains(previous) || following.equals("type") || following.equals("all")) {
            return;
        }
        int start = token.start();
        do {
            next();
            int line = token.line();
            String name = readName();
            if (!name.isEmpty()) {
                useClauses.add(new UseClause(name, line, start));
            }
        } while (token.is(","));
        hidden.add(new Range(start, token.is(";") ? token.end() : token.start()));
        again = !token.is(";");
    }
}
