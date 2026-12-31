package com.codeatlas.parser.java;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.ConditionalExpr;
import com.github.javaparser.ast.stmt.CatchClause;
import com.github.javaparser.ast.stmt.DoStmt;
import com.github.javaparser.ast.stmt.ForEachStmt;
import com.github.javaparser.ast.stmt.ForStmt;
import com.github.javaparser.ast.stmt.IfStmt;
import com.github.javaparser.ast.stmt.SwitchEntry;
import com.github.javaparser.ast.stmt.WhileStmt;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Computes McCabe cyclomatic complexity for a method body.
 *
 * <p>Complexity starts at 1 and increments for each decision point: {@code if},
 * {@code for}, {@code while}, {@code do}, each non-default {@code switch} label,
 * each {@code catch}, each ternary, and each {@code &&}/{@code ||}. This is the
 * standard, deterministic definition &mdash; no heuristics, no AI.
 *
 * <p>A local or anonymous class in the body has its own methods, so their decisions do not count.
 * A lambda has no name of its own, so its decisions belong to the method.
 */
final class ComplexityVisitor {

    private ComplexityVisitor() {
    }

    static int complexity(Node body) {
        int complexity = 1;
        Deque<Node> open = new ArrayDeque<>(); // not recursive: code can be nested deeply
        open.push(body);
        while (!open.isEmpty()) {
            Node node = open.pop();
            if (node instanceof BodyDeclaration<?>) {
                continue; // a local class, or a member of an anonymous class
            }
            complexity += decisions(node);
            node.getChildNodes().forEach(open::push);
        }
        return complexity;
    }

    private static int decisions(Node node) {
        if (node instanceof SwitchEntry entry) {
            return entry.getLabels().size(); // "default" is no label
        }
        if (node instanceof BinaryExpr binary) {
            return binary.getOperator() == BinaryExpr.Operator.AND || binary.getOperator() == BinaryExpr.Operator.OR
                    ? 1 : 0;
        }
        return node instanceof IfStmt || node instanceof ForStmt || node instanceof ForEachStmt
                || node instanceof WhileStmt || node instanceof DoStmt || node instanceof CatchClause
                || node instanceof ConditionalExpr ? 1 : 0;
    }
}
