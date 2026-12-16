package com.terminalvelocitycabbage.tvscript.ast;

import com.terminalvelocitycabbage.tvscript.ast.Expression;
import com.terminalvelocitycabbage.tvscript.parsing.Token;
import java.util.List;

/**
 * Base interface for all statements in TVScript.
 */
public interface Statement {

    /**
     * Visitor interface for statements.
     * @param <R> The return type of the visitor methods.
     */
    interface Visitor<R> {
        default R visitBlockStatement(BlockStatement stmt) { return null; }
        default R visitExpressionStatement(ExpressionStatement stmt) { return null; }
        default R visitIfStatement(IfStatement stmt) { return null; }
        default R visitPrintStatement(PrintStatement stmt) { return null; }
        default R visitVarStatement(VarStatement stmt) { return null; }
        default R visitPassStatement(PassStatement stmt) { return null; }
        default R visitWhileStatement(WhileStatement stmt) { return null; }
        default R visitForStatement(ForStatement stmt) { return null; }
        default R visitBreakStatement(BreakStatement stmt) { return null; }
        default R visitContinueStatement(ContinueStatement stmt) { return null; }
        default R visitMatchStatement(MatchStatement stmt) { return null; }
        default R visitImportStatement(ImportStatement stmt) { return null; }
        default R visitFunctionStatement(FunctionStatement stmt) { return null; }
        default R visitReturnStatement(ReturnStatement stmt) { return null; }
        default R visitClassStatement(ClassStatement stmt) { return null; }
        default R visitTraitStatement(TraitStatement stmt) { return null; }
        default R visitTypeStatement(TypeStatement stmt) { return null; }
        default R visitConstraintStatement(ConstraintStatement stmt) { return null; }
        default R visitEnumStatement(EnumStatement stmt) { return null; }
        default R visitEventStatement(EventStatement stmt) { return null; }
        default R visitOnStatement(OnStatement stmt) { return null; }
        default R visitDispatchStatement(DispatchStatement stmt) { return null; }
    }

    /**
     * Accepts a visitor.
     * @param visitor The visitor to accept.
     * @param <R> The return type of the visitor.
     * @return The result of the visitor.
     */
    <R> R accept(Visitor<R> visitor);

    record BlockStatement(List<Statement> statements) implements Statement {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitBlockStatement(this);
        }
    }

    record ExpressionStatement(Expression expression) implements Statement {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitExpressionStatement(this);
        }
    }

    record IfStatement(Token keyword, Expression condition, Statement thenBranch, Statement elseBranch) implements Statement {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitIfStatement(this);
        }
    }

    record PrintStatement(Token keyword, Expression expression) implements Statement {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitPrintStatement(this);
        }
    }

    record VarStatement(Token type, Token name, Expression initializer, boolean isConst, Token visibility, boolean isShared) implements Statement, VisibleElement {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitVarStatement(this);
        }
    }

    record PassStatement() implements Statement {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitPassStatement(this);
        }
    }

    record WhileStatement(Token keyword, Expression condition, Statement body) implements Statement {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitWhileStatement(this);
        }
    }

    record ForStatement(Token keyword, Token type, Token name, Token valueType, Token valueName, Expression range, Statement body) implements Statement {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitForStatement(this);
        }
    }

    record BreakStatement(Token keyword) implements Statement {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitBreakStatement(this);
        }
    }

    record ContinueStatement(Token keyword) implements Statement {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitContinueStatement(this);
        }
    }

    record MatchStatement(Token keyword, Expression condition, List<Case> cases, Statement defaultBranch) implements Statement {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitMatchStatement(this);
        }

        public record Case(List<Expression> patterns, Statement branch) {}
    }

    record ImportStatement(Token module, List<ImportItem> items, Token alias) implements Statement {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitImportStatement(this);
        }

        public record ImportItem(Token name, Token alias) {}
    }

    record GenericParameter(Token name, Token superclassConstraint, List<Token> traitConstraints) {}

    record ConstraintStatement(Token name, Token superclassConstraint, List<Token> traitConstraints, Token visibility) implements Statement, VisibleElement {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitConstraintStatement(this);
        }
    }

    record FunctionStatement(Token name, List<Parameter> parameters, Token returnType, Statement body, List<GenericParameter> genericParameters, boolean isOverride, boolean isDefault, Token visibility) implements Statement, VisibleElement {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitFunctionStatement(this);
        }

        public record Parameter(Token type, Token name, Expression defaultValue) {}
    }

    record ReturnStatement(Token keyword, Expression value) implements Statement {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitReturnStatement(this);
        }
    }

    record ClassStatement(Token name, List<GenericParameter> genericParameters, Token superclass, List<Token> traits, List<VarStatement> fields, List<FunctionStatement> methods, List<FunctionStatement> staticMethods, List<FunctionStatement> constructors, boolean isNative, Token visibility) implements Statement, VisibleElement {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitClassStatement(this);
        }
    }

    record TraitStatement(Token name, List<GenericParameter> genericParameters, List<Token> traits, List<VarStatement> fields, List<FunctionStatement> methods, Token visibility) implements Statement, VisibleElement {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitTraitStatement(this);
        }
    }

    record TypeStatement(Token name, List<GenericParameter> genericParameters, List<Token> traits, List<VarStatement> fields, List<FunctionStatement> methods, List<FunctionStatement> operators, Token visibility) implements Statement, VisibleElement {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitTypeStatement(this);
        }
    }

    /** The parameters of an enum are the fields of each of its values */
    record EnumStatement(Token name, List<VarStatement> fields, List<Value> values, Token visibility) implements Statement, VisibleElement {
        public record Value(Token name, List<Expression.Argument> arguments) {}

        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitEnumStatement(this);
        }
    }

    record EventStatement(Token name, List<VarStatement> fields, boolean isNative, Token visibility) implements Statement, VisibleElement {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitEventStatement(this);
        }
    }

    record OnStatement(Token eventName, List<ListenerParameter> parameters, Statement body) implements Statement {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitOnStatement(this);
        }

        public record ListenerParameter(Token type, Token name, Expression filter) {}
    }

    record DispatchStatement(Token eventName, List<Expression.Argument> arguments) implements Statement {
        @Override
        public <R> R accept(Visitor<R> visitor) {
            return visitor.visitDispatchStatement(this);
        }
    }
}
