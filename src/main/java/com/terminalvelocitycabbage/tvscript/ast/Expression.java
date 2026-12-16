package com.terminalvelocitycabbage.tvscript.ast;

import com.terminalvelocitycabbage.tvscript.parsing.Token;
import com.terminalvelocitycabbage.tvscript.parsing.TokenType;
import com.terminalvelocitycabbage.tvscript.ast.Statement.FunctionStatement.Parameter;
import java.util.List;

/**
 * Base interface for all expressions in TVScript.
 */
public interface Expression {

    /**
     * Visitor interface for expressions.
     * @param <R> The return type of the visitor methods.
     */
    interface Visitor<R> {
        default R visitBinaryExpression(BinaryExpression expr) { return null; }
        default R visitGroupingExpression(GroupingExpression expr) { return null; }
        default R visitLiteralExpression(LiteralExpression expr) { return null; }
        default R visitLogicalExpression(LogicalExpression expr) { return null; }
        default R visitUnaryExpression(UnaryExpression expr) { return null; }
        default R visitTernaryExpression(TernaryExpression expr) { return null; }
        default R visitInterpolationExpression(InterpolationExpression expr) { return null; }
        default R visitVariableExpression(VariableExpression expr) { return null; }
        default R visitNativeExpression(NativeExpression expr) { return null; }
        default R visitAssignExpression(AssignExpression expr) { return null; }
        default R visitCompoundAssignExpression(CompoundAssignExpression expr) { return null; }
        default R visitRangeExpression(RangeExpression expr) { return null; }
        default R visitMatchExpression(MatchExpression expr) { return null; }
        default R visitCallExpression(CallExpression expr) { return null; }
        default R visitFunctionExpression(FunctionExpression expr) { return null; }
        default R visitGetExpression(GetExpression expr) { return null; }
        default R visitSetExpression(SetExpression expr) { return null; }
        default R visitIndexExpression(IndexExpression expr) { return null; }
        default R visitIndexSetExpression(IndexSetExpression expr) { return null; }
        default R visitSliceExpression(SliceExpression expr) { return null; }
        default R visitCollectionLiteralExpression(CollectionLiteralExpression expr) { return null; }
        default R visitThisExpression(ThisExpression expr) { return null; }
        default R visitNewExpression(NewExpression expr) { return null; }
        default R visitSuperExpression(SuperExpression expr) { return null; }
        default R visitTypeBinaryExpression(TypeBinaryExpression expr) { return null; }
        default R visitPresentExpression(PresentExpression expr) { return null; }
        default R visitSafeExpression(SafeExpression expr) { return null; }
    }

    /**
     * Accepts a visitor.
     * @param visitor The visitor to accept.
     * @param <R> The return type of the visitor.
     * @return The result of the visitor.
     */
    <R> R accept(Visitor<R> visitor);

    record BinaryExpression(Expression left, Token operator, Expression right) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitBinaryExpression(this);
        }
    }

    record GroupingExpression(Expression expression) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitGroupingExpression(this);
        }
    }

    record LiteralExpression(Object value) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitLiteralExpression(this);
        }
    }

    record LogicalExpression(Expression left, Token operator, Expression right) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitLogicalExpression(this);
        }
    }

    record UnaryExpression(Token operator, Expression right) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitUnaryExpression(this);
        }
    }

    record TernaryExpression(Expression condition, Token operator, Expression thenBranch, Expression elseBranch) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitTernaryExpression(this);
        }
    }

    record InterpolationExpression(List<Expression> expressions) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitInterpolationExpression(this);
        }
    }

    record VariableExpression(Token name) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitVariableExpression(this);
        }
    }

    record NativeExpression(Token keyword, Token name) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitNativeExpression(this);
        }
    }

    record AssignExpression(Token name, Expression value) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitAssignExpression(this);
        }
    }

    /** target += value and the like. increments and decrements evaluate to the old value, as in Java */
    record CompoundAssignExpression(Expression target, Token operator, Expression value, boolean returnsOldValue) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitCompoundAssignExpression(this);
        }

        /** target = oldValue + value */
        public Expression toAssignment(Expression target, Expression oldValue) {
            return Expression.assign(target, new BinaryExpression(oldValue, operator, value));
        }
    }

    /** The expression assigning to a variable, member or element, or null if the target isn't one */
    static Expression assign(Expression target, Expression value) {
        return switch (target) {
            case VariableExpression variable -> new AssignExpression(variable.name(), value);
            case GetExpression get -> new SetExpression(get.object(), get.name(), value);
            case IndexExpression index -> new IndexSetExpression(index.object(), index.bracket(), index.index(), value);
            default -> null;
        };
    }

    record RangeExpression(Token operator, Expression start, Expression end) implements Expression {
        /** The end if it's included, or the integer before it for ..< */
        public Expression lastValue() {
            if (end == null || operator.type() != TokenType.DOT_DOT_LESS) return end;
            return new BinaryExpression(end, new Token(TokenType.MINUS, operator.lexeme(), null, operator.line()), new LiteralExpression(1L));
        }

        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitRangeExpression(this);
        }
    }

    record MatchExpression(Token keyword, Expression condition, List<Case> cases, Expression defaultBranch) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitMatchExpression(this);
        }

        public record Case(List<Expression> patterns, Expression branch) {}
    }

    public record Argument(Token name, Expression value) {
        public boolean isNamed() {
            return name != null;
        }
    }

    public record MapEntry(Expression key, Expression value) {}

    record CallExpression(Expression callee, Token paren, List<Argument> arguments, List<Token> typeArguments, boolean nativeCall) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitCallExpression(this);
        }
    }

    record FunctionExpression(List<Parameter> parameters, Token returnType, Statement body) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitFunctionExpression(this);
        }
    }

    record GetExpression(Expression object, Token name) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitGetExpression(this);
        }
    }

    record SetExpression(Expression object, Token name, Expression value) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitSetExpression(this);
        }
    }

    record IndexExpression(Expression object, Token bracket, Expression index) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitIndexExpression(this);
        }
    }

    record IndexSetExpression(Expression object, Token bracket, Expression index, Expression value) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitIndexSetExpression(this);
        }
    }

    record SliceExpression(Expression object, Token bracket, Expression start, Expression end) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitSliceExpression(this);
        }
    }

    record CollectionLiteralExpression(
            Token keyword,
            Token collectionType,
            Expression size,
            List<Expression> elements,
            List<MapEntry> entries
    ) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitCollectionLiteralExpression(this);
        }
    }

    /** value?, whether it isn't none. As the condition of an if, value ? alias also names the value inside of it */
    record PresentExpression(Expression value, Token operator, Token alias) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitPresentExpression(this);
        }
    }

    /** object?.access, or none if the object is. The access is everything after the ?, and uses the object as the variable value */
    record SafeExpression(Expression object, Token value, Expression access) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitSafeExpression(this);
        }
    }

    record ThisExpression(Token keyword) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitThisExpression(this);
        }
    }

    record NewExpression(Token keyword, Expression callee, List<Argument> arguments, List<Token> typeArguments) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitNewExpression(this);
        }
    }

    record SuperExpression(Token keyword, Token method, Token traitName) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitSuperExpression(this);
        }
    }

    record TypeBinaryExpression(Expression left, Token operator, Token typeName, Token alias) implements Expression {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitTypeBinaryExpression(this);
        }
    }
}
