package com.terminalvelocitycabbage.tvscript.execution;

import com.terminalvelocitycabbage.tvscript.ast.Expression;
import com.terminalvelocitycabbage.tvscript.ast.Expression.*;
import com.terminalvelocitycabbage.tvscript.execution.Environment.VariableInfo;
import com.terminalvelocitycabbage.tvscript.execution.values.*;
import com.terminalvelocitycabbage.tvscript.parsing.Token;
import com.terminalvelocitycabbage.tvscript.parsing.TokenType;
import com.terminalvelocitycabbage.tvscript.errors.RuntimeError;
import com.terminalvelocitycabbage.tvscript.util.AstUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class ExpressionInterpreter implements Expression.Visitor<Object> {

    private final Interpreter interpreter;

    public ExpressionInterpreter(Interpreter interpreter) {
        this.interpreter = interpreter;
    }

    @Override
    public Object visitTernaryExpression(TernaryExpression expr) {
        Object condition = interpreter.evaluate(expr.condition());

        if (interpreter.isTruthy(expr.operator(), condition)) {
            return interpreter.evaluate(expr.thenBranch());
        } else {
            return interpreter.evaluate(expr.elseBranch());
        }
    }

    @Override
    public Object visitInterpolationExpression(InterpolationExpression expr) {
        StringBuilder builder = new StringBuilder();
        for (Expression expression : expr.expressions()) {
            builder.append(interpreter.stringify(interpreter.evaluate(expression)));
        }
        return builder.toString();
    }

    @Override
    public Object visitVariableExpression(VariableExpression expr) {
        VariableInfo info = interpreter.environment.find(expr.name().lexeme());
        return info != null ? info.value : interpreter.findType(expr.name().lexeme());
    }

    @Override
    public Object visitNativeExpression(NativeExpression expr) {
        return nativeFunction(expr.name());
    }

    private TVScriptNativeFunction nativeFunction(Token name) {
        TVScriptNativeFunction function = interpreter.environment.getNativeFunction(name.lexeme());
        if (function == null) throw new RuntimeError(name, "'" + name.lexeme() + "' is not a native function.");
        return function;
    }

    @Override
    public Object visitAssignExpression(AssignExpression expr) {
        Object value = interpreter.evaluate(expr.value());
        Object previousValue = interpreter.environment.get(expr.name());
        interpreter.preserveCollectionTypeConstraints(previousValue, value, expr.name());
        interpreter.environment.assign(expr.name(), value);
        return value;
    }

    @Override
    public Object visitCompoundAssignExpression(CompoundAssignExpression expr) {
        // evaluates what the target belongs to once, so next().count += 1 calls next() once. Names may be qualified, so they stay as they are
        Expression target = switch (expr.target()) {
            case GetExpression get when AstUtils.flattenQualifiedName(get) == null ->
                    new GetExpression(new LiteralExpression(interpreter.evaluate(get.object())), get.name());
            case IndexExpression index -> new IndexExpression(new LiteralExpression(interpreter.evaluate(index.object())), index.bracket(),
                    new LiteralExpression(interpreter.evaluate(index.index())));
            default -> expr.target();
        };
        Object oldValue = interpreter.evaluate(target);
        Object newValue = interpreter.evaluate(expr.toAssignment(target, new LiteralExpression(oldValue)));
        return expr.returnsOldValue() ? oldValue : newValue;
    }

    @Override
    public Object visitRangeExpression(RangeExpression expr) {
        if (!(interpreter.evaluate(expr.start()) instanceof Long start) || !(interpreter.evaluate(expr.lastValue()) instanceof Long end)) {
            throw new RuntimeError(expr.operator(), "Range bounds must be integers.");
        }
        return new RangeValue(start, end);
    }

    @Override
    public Object visitBinaryExpression(BinaryExpression expr) {
        Object left = interpreter.evaluate(expr.left());
        Object right = interpreter.evaluate(expr.right());

        Object overloadedResult = interpreter.tryEvaluateOverloadedBinary(expr.operator(), left, right);
        if (overloadedResult != Interpreter.NO_OPERATOR_OVERLOAD) {
            return overloadedResult;
        }

        return switch (expr.operator().type()) {
            case GREATER, GREATER_EQUAL, LESS, LESS_EQUAL -> {
                interpreter.checkNumberOperands(expr.operator(), left, right);
                if (left instanceof Long l && right instanceof Long r) {
                    yield interpreter.evaluateComparisonResult(expr.operator(), Long.compare(l, r));
                }
                double l = ((Number) left).doubleValue();
                double r = ((Number) right).doubleValue();
                yield interpreter.evaluateComparisonResult(expr.operator(), l - r);
            }
            case BANG_EQUAL -> !interpreter.isEqual(left, right);
            case EQUAL_EQUAL -> interpreter.isEqual(left, right);
            case MINUS -> {
                interpreter.checkNumberOperands(expr.operator(), left, right);
                if (left instanceof Long && right instanceof Long) yield (long) left - (long) right;
                yield ((Number) left).doubleValue() - ((Number) right).doubleValue();
            }
            case PLUS -> {
                if (left instanceof Long && right instanceof Long) yield (long) left + (long) right;
                interpreter.checkNumberOperands(expr.operator(), left, right);
                yield ((Number) left).doubleValue() + ((Number) right).doubleValue();
            }
            case SLASH -> {
                interpreter.checkNumberOperands(expr.operator(), left, right);
                if (right instanceof Long && (long) right == 0) throw new RuntimeError(expr.operator(), "Division by zero.");
                if (right instanceof Double && (double) right == 0) throw new RuntimeError(expr.operator(), "Division by zero.");
                if (left instanceof Long && right instanceof Long) yield (long) left / (long) right;
                yield ((Number) left).doubleValue() / ((Number) right).doubleValue();
            }
            case STAR -> {
                interpreter.checkNumberOperands(expr.operator(), left, right);
                if (left instanceof Long && right instanceof Long) yield (long) left * (long) right;
                yield ((Number) left).doubleValue() * ((Number) right).doubleValue();
            }
            case PERCENT -> {
                interpreter.checkNumberOperands(expr.operator(), left, right);
                if (right instanceof Long && (long) right == 0) throw new RuntimeError(expr.operator(), "Modulo by zero.");
                if (right instanceof Double && (double) right == 0) throw new RuntimeError(expr.operator(), "Modulo by zero.");
                if (left instanceof Long && right instanceof Long) yield (long) left % (long) right;
                yield ((Number) left).doubleValue() % ((Number) right).doubleValue();
            }
            case BITAND, BITOR, BITXOR, SHIFTLEFT, SHIFTRIGHT -> {
                if (!(left instanceof Long l) || !(right instanceof Long r)) throw new RuntimeError(expr.operator(), "Operands must be integers.");
                yield switch (expr.operator().type()) {
                    case BITAND -> l & r;
                    case BITOR -> l | r;
                    case BITXOR -> l ^ r;
                    case SHIFTLEFT -> l << r;
                    default -> l >> r;
                };
            }
            default -> null;
        };
    }

    @Override
    public Object visitGroupingExpression(GroupingExpression expr) {
        return interpreter.evaluate(expr.expression());
    }

    @Override
    public Object visitLiteralExpression(LiteralExpression expr) {
        return expr.value();
    }

    @Override
    public Object visitLogicalExpression(LogicalExpression expr) {
        Object left = interpreter.evaluate(expr.left());
        // after an optional 'and' gives none or the right side, and 'or' the value or a default
        boolean isOptional = interpreter.isOptionalOperator(expr);
        boolean isSet = isOptional ? left != null : interpreter.isTruthy(expr.operator(), left);
        if (isSet == (expr.operator().type() == TokenType.OR)) return left;

        Object right = interpreter.evaluate(expr.right());
        return isOptional ? right : (Object) interpreter.isTruthy(expr.operator(), right);
    }

    @Override
    public Object visitPresentExpression(PresentExpression expr) {
        return interpreter.evaluate(expr.value()) != null;
    }

    @Override
    public Object visitSafeExpression(SafeExpression expr) {
        Object object = interpreter.evaluate(expr.object());
        if (object == null) return null;
        Environment scope = new Environment(interpreter.environment);
        scope.define(expr.value(), object, TokenType.VAR, true);
        return interpreter.evaluate(expr.access(), scope);
    }

    @Override
    public Object visitUnaryExpression(UnaryExpression expr) {
        Object right = interpreter.evaluate(expr.right());

        Object overloadedResult = interpreter.tryEvaluateOverloadedUnary(expr.operator(), right);
        if (overloadedResult != Interpreter.NO_OPERATOR_OVERLOAD) {
            return overloadedResult;
        }

        return switch (expr.operator().type()) {
            case BANG -> !interpreter.isTruthy(expr.operator(), right);
            case MINUS -> {
                interpreter.checkNumberOperand(expr.operator(), right);
                if (right instanceof Long) yield -(long) right;
                yield -(double) right;
            }
            default -> null;
        };
    }

    @Override
    public Object visitMatchExpression(MatchExpression expr) {
        Object condition = interpreter.evaluate(expr.condition());

        for (MatchExpression.Case matchCase : expr.cases()) {
            for (Expression pattern : matchCase.patterns()) {
                Object patternValue = interpreter.evaluate(pattern);
                if (interpreter.matchPattern(condition, patternValue)) {
                    return interpreter.evaluate(matchCase.branch());
                }
            }
        }

        if (expr.defaultBranch() != null) {
            return interpreter.evaluate(expr.defaultBranch());
        }

        throw new RuntimeError(expr.keyword(), "Match expression not exhaustive.");
    }
    @Override
    public Object visitCallExpression(CallExpression expr) {
        Object callee = expr.nativeCall() && expr.callee() instanceof VariableExpression function ? nativeFunction(function.name()) : interpreter.evaluate(expr.callee());

        if (!(callee instanceof TVScriptCallable)) {
            throw new RuntimeError(expr.paren(), "Can only call functions and classes.");
        }

        return ((TVScriptCallable) callee).call(interpreter, interpreter.evaluateArguments(expr.arguments()), expr.paren());
    }

    // The variable or definition of another script that a name like network.Client refers to, unless it starts with something of this one
    private VariableInfo findQualified(Expression object, Token name) {
        String qualifier = AstUtils.flattenQualifiedName(object);
        if (qualifier == null || interpreter.environment.find(qualifier.split("\\.")[0]) != null) return null;
        return interpreter.environment.find(qualifier + "." + name.lexeme());
    }

    @Override
    public Object visitGetExpression(GetExpression expr) {
        VariableInfo qualified = findQualified(expr.object(), expr.name());
        if (qualified != null) return qualified.value;

        Object object = interpreter.evaluate(expr.object());
        TVScriptCallable universal = interpreter.universalMember(object, expr.name().lexeme());
        if (object != null && universal != null
                && !(object instanceof TVScriptInstance instance && instance.getType().findMethod(expr.name().lexeme()) != null)) {
            return universal;
        }
        if (object instanceof ScriptValue scriptValue) {
            return scriptValue.get(interpreter, expr.name());
        }

        throw new RuntimeError(expr.name(), "Object of type '" + interpreter.runtimeTypeName(object) + "' does not have properties.");
    }

    @Override
    public Object visitSetExpression(SetExpression expr) {
        VariableInfo qualified = findQualified(expr.object(), expr.name());
        if (qualified != null) {
            Object value = interpreter.evaluate(expr.value());
            interpreter.preserveCollectionTypeConstraints(qualified.value, value, expr.name());
            Environment.assign(qualified, expr.name(), value);
            return value;
        }

        Object object = interpreter.evaluate(expr.object());
        Object value = interpreter.evaluate(expr.value());

        if (object instanceof ScriptValue scriptValue) {
            scriptValue.set(interpreter, expr.name(), value);
            return value;
        }

        throw new RuntimeError(expr.name(), "Object of type '" + interpreter.runtimeTypeName(object) + "' does not support property assignment.");
    }

    @Override
    public Object visitThisExpression(ThisExpression expr) {
        return interpreter.environment.get(expr.keyword());
    }

    @Override
    public Object visitSuperExpression(SuperExpression expr) {
        // Find the object instance ('this') and its class
        TVScriptInstance instance = (TVScriptInstance) interpreter.environment.get(new Token(TokenType.THIS, "this", null, 0));

        if (expr.traitName() != null) {
            // Trait.super.method()
            Object traitObj = interpreter.findType(expr.traitName().lexeme());
            if (!(traitObj instanceof TVScriptTrait)) {
                throw new RuntimeError(expr.traitName(), "Identifier before '.super' must be a trait.");
            }
            TVScriptTrait trait = (TVScriptTrait) traitObj;
            TVScriptFunction method = trait.findMethod(expr.method().lexeme());

            if (method == null) {
                throw new RuntimeError(expr.method(), "Undefined property '" + expr.method().lexeme() + "' in trait '" + trait.getName() + "'.");
            }

            return method.bind(instance);
        }

        // the class, type or trait this method was declared in (see StatementInterpreter.memberScope), not the instance's class: an
        // inherited method would otherwise find itself again and recurse forever
        Object declaring = interpreter.environment.get("class");

        if (expr.method().lexeme().equals("constructor")) {
            TVScriptClass superclass = declaring instanceof TVScriptClass klass ? klass.superclass : null;
            if (superclass == null) {
                throw new RuntimeError(expr.keyword(), "Class '" + instance.getType().name + "' has no superclass.");
            }
            // which constructor runs depends on the arguments, as with new
            return new TVScriptCallable() {
                @Override
                public int arity() {
                    return 0;
                }

                @Override
                public Object call(Interpreter callInterpreter, Map<String, Object> arguments, Token callToken) {
                    superclass.construct(instance, callInterpreter, arguments, callToken);
                    return null;
                }
            };
        }

        String methodName = expr.method().lexeme();
        TVScriptFunction method = declaring instanceof TVScriptTrait trait
                ? TVScriptTrait.findDefaultMethod(trait.supertraits, methodName)
                : ((TVScriptClass) declaring).findInheritedMethod(methodName);

        if (method == null) {
            throw new RuntimeError(expr.method(), "Undefined property '" + expr.method().lexeme() + "'.");
        }

        return method.bind(instance);
    }
    @Override
    public Object visitIndexExpression(IndexExpression expr) {
        Object object = interpreter.evaluate(expr.object());
        Object index = interpreter.evaluate(expr.index());

        if (object instanceof TVList list && index instanceof RangeValue(long start, long end)) return list.slice(start, end, false);
        if (object instanceof ScriptValue scriptValue) {
            return scriptValue.getAt(interpreter, expr.bracket(), index);
        }

        throw new RuntimeError(expr.bracket(), "Object of type '" + interpreter.runtimeTypeName(object) + "' does not support index access.");
    }

    @Override
    public Object visitIndexSetExpression(IndexSetExpression expr) {
        Object object = interpreter.evaluate(expr.object());
        Object index = interpreter.evaluate(expr.index());
        Object value = interpreter.evaluate(expr.value());

        if (object instanceof ScriptValue scriptValue) {
            scriptValue.setAt(interpreter, expr.bracket(), index, value);
            return value;
        }

        throw new RuntimeError(expr.bracket(), "Object of type '" + interpreter.runtimeTypeName(object) + "' does not support index assignment.");
    }

    @Override
    public Object visitSliceExpression(SliceExpression expr) {
        Object object = interpreter.evaluate(expr.object());
        if (!(object instanceof TVList list)) {
            throw new RuntimeError(expr.bracket(), "Only lists support slicing.");
        }

        int size = list.values().size();
        if (size == 0) {
            return new TVList(new ArrayList<>(), list.elementType());
        }

        Long startValue = interpreter.evaluateOptionalIndex(expr.bracket(), expr.start(), true);
        // ..<0 ends at -1, which is an empty slice instead of a negative index
        boolean exclusive = expr.end() instanceof BinaryExpression end && end.operator().lexeme().equals("..<");
        Long endValue = interpreter.evaluateOptionalIndex(expr.bracket(), expr.end(), !exclusive);

        long start = startValue == null ? 0 : startValue;
        long end = endValue == null ? size - 1 : endValue;
        if (exclusive && start > end) return new TVList(new ArrayList<>(), list.elementType());

        if (start >= size) {
            throw new RuntimeError(expr.bracket(), "List index " + start + " is out of bounds for size " + size + ".");
        }
        if (end >= size) {
            throw new RuntimeError(expr.bracket(), "List index " + end + " is out of bounds for size " + size + ".");
        }

        if (start > end) {
            return new TVList(new ArrayList<>(), list.elementType());
        }

        return new TVList(new ArrayList<>(list.values().subList((int) start, (int) end + 1)), list.elementType());
    }

    @Override
    public Object visitFunctionExpression(FunctionExpression expr) {
        return new TVScriptFunction(expr, interpreter.environment);
    }

    @Override
    public Object visitCollectionLiteralExpression(CollectionLiteralExpression expr) {
        if (expr.collectionType().type() == TokenType.LIST) {
            if (expr.size() != null) {
                Object sizeValue = interpreter.evaluate(expr.size());
                if (!(sizeValue instanceof Long integerSize)) {
                    throw new RuntimeError(expr.keyword(), "List size must be an integer.");
                }
                if (integerSize < 0) {
                    throw new RuntimeError(expr.keyword(), "List size must be non-negative.");
                }

                List<Object> values = new ArrayList<>();
                for (int i = 0; i < integerSize; i++) {
                    values.add(null);
                }
                return new TVList(values, null);
            }

            List<Object> elements = new ArrayList<>();
            for (Expression element : expr.elements()) {
                elements.add(interpreter.evaluate(element));
            }
            return new TVList(elements, null);
        }

        if (expr.collectionType().type() == TokenType.SET) {
            Set<Object> values = new LinkedHashSet<>();
            for (Expression element : expr.elements()) {
                values.add(interpreter.evaluate(element));
            }
            return new TVSet(values, null);
        }

        if (expr.collectionType().type() == TokenType.MAP) {
            Map<Object, Object> values = new LinkedHashMap<>();
            for (MapEntry entry : expr.entries()) {
                values.put(interpreter.evaluate(entry.key()), interpreter.evaluate(entry.value()));
            }
            return new TVMap(values, null, null);
        }

        throw new RuntimeError(expr.keyword(), "Unsupported collection type.");
    }

    @Override
    public Object visitTypeBinaryExpression(TypeBinaryExpression expr) {
        Object left = interpreter.evaluate(expr.left());

        if (expr.operator().type() == TokenType.IS) {
            boolean matches = interpreter.isInstance(left, expr.typeName());
            if (expr.alias() != null && matches) {
                interpreter.environment.define(expr.alias(), left, TokenType.VAR, true);
            }
            return matches;
        }

        if (expr.operator().type() == TokenType.HAS) {
            Object traitObj = interpreter.findType(expr.typeName().lexeme());
            if (!(traitObj instanceof TVScriptTrait trait)) {
                throw new RuntimeError(expr.typeName(), "Expected trait name after 'has'.");
            }
            return interpreter.checkHasTrait(left, trait);
        }

        if (expr.operator().type() == TokenType.AS) {
            // types with a default value can't be none
            String type = expr.typeName().lexeme();
            if (left == null ? type.endsWith("?") || interpreter.defaultValue(type) == null : interpreter.matchesTypeName(left, type)) {
                return interpreter.convert(expr.typeName(), left, expr.operator(), interpreter.environment);
            }
            throw new RuntimeError(expr.operator(), "Cannot cast value to " + expr.typeName().lexeme() + ".");
        }

        return null;
    }

    @Override
    public Object visitNewExpression(NewExpression expr) {
        Object callee = interpreter.findType(AstUtils.flattenQualifiedName(expr.callee()));

        if (!(callee instanceof TVScriptClass)) {
            throw new RuntimeError(expr.keyword(), "Can only use 'new' with classes.");
        }

        return ((TVScriptClass) callee).instantiate(interpreter, interpreter.evaluateArguments(expr.arguments()), expr.keyword());
    }
}
