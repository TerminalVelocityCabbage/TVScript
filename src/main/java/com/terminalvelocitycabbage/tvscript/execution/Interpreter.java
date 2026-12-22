package com.terminalvelocitycabbage.tvscript.execution;

import com.terminalvelocitycabbage.tvscript.analysis.TypeChecker;
import com.terminalvelocitycabbage.tvscript.errors.DefaultDiagnosticReporter;
import com.terminalvelocitycabbage.tvscript.errors.DiagnosticReporter;
import com.terminalvelocitycabbage.tvscript.execution.values.*;
import com.terminalvelocitycabbage.tvscript.util.AstUtils;
import com.terminalvelocitycabbage.tvscript.ast.Expression;
import com.terminalvelocitycabbage.tvscript.ast.Expression.LogicalExpression;
import com.terminalvelocitycabbage.tvscript.ast.Statement;
import com.terminalvelocitycabbage.tvscript.ast.VisibleElement;

import static com.terminalvelocitycabbage.tvscript.ast.Statement.*;
import com.terminalvelocitycabbage.tvscript.errors.RuntimeError;
import com.terminalvelocitycabbage.tvscript.parsing.Token;
import com.terminalvelocitycabbage.tvscript.parsing.TokenType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Executes the AST by visiting each node.
 */
public class Interpreter {

    static final Object NO_OPERATOR_OVERLOAD = new Object();

    static class BreakException extends RuntimeException {
        BreakException() { super(null, null, false, false); }
    }

    static class ContinueException extends RuntimeException {
        ContinueException() { super(null, null, false, false); }
    }

    final Environment configuredGlobals;
    Environment environment;
    final EventSystem eventSystem;
    final List<Runnable> initializers = new ArrayList<>(); // "on InitializedEvent" blocks of the script being loaded
    private final DiagnosticReporter reporter;
    private final Set<LogicalExpression> optionalOperators = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Expression> decimals = Collections.newSetFromMap(new IdentityHashMap<>());

    private final Map<String, ScriptEnvironment> scripts = new HashMap<>();
    private final Map<NativeClass, TVScriptClass> undeclaredNativeClasses = new HashMap<>(); // used without a native class statement

    private final ExpressionInterpreter expressionInterpreter = new ExpressionInterpreter(this);
    private final StatementInterpreter statementInterpreter = new StatementInterpreter(this);

    public Interpreter() {
        this(new DefaultDiagnosticReporter());
    }

    public Interpreter(DiagnosticReporter reporter) {
        this(new Environment(), reporter);
    }

    public Interpreter(Environment configuredGlobals) {
        this(configuredGlobals, new DefaultDiagnosticReporter());
    }

    public Interpreter(Environment configuredGlobals, DiagnosticReporter reporter) {
        this(configuredGlobals, new TVEventsEventSystem(), reporter);
    }

    public Interpreter(Environment configuredGlobals, EventSystem eventSystem) {
        this(configuredGlobals, eventSystem, new DefaultDiagnosticReporter());
    }

    public Interpreter(Environment configuredGlobals, EventSystem eventSystem, DiagnosticReporter reporter) {
        this.configuredGlobals = configuredGlobals;
        this.environment = script("default");
        this.eventSystem = eventSystem;
        this.reporter = reporter;
    }

    /** Adds what the checker found out about scripts that will be run, as types aren't known here */
    public void addTypes(TypeChecker checker) {
        optionalOperators.addAll(checker.optionalOperators());
        decimals.addAll(checker.decimals());
    }

    boolean isOptionalOperator(LogicalExpression expression) {
        return optionalOperators.contains(expression);
    }

    public void reset() {
        scripts.clear();
        environment = script("default");
    }

    private ScriptEnvironment script(String path) {
        return scripts.computeIfAbsent(AstUtils.getScriptIdentifier(path), id -> new ScriptEnvironment(id, configuredGlobals, scripts));
    }

    /** Makes the definitions of a script known, without running any yet. Scripts that use each other have to be declared before the first runs */
    public void declare(List<Statement> statements, String path) {
        ScriptEnvironment script = script(path);
        for (Statement statement : statements) {
            if (statement instanceof ImportStatement importStatement) script.addImport(importStatement);
            if (statement instanceof VisibleElement definition) {
                script.defineLate(AstUtils.definitionKey(definition), () -> executeBlock(List.of(statement), script));
            }
        }
    }

    /** Runs a script that doesn't use others */
    public void interpret(List<Statement> statements) {
        declare(statements, "default");
        interpret(statements, "default");
    }

    /** Runs a declared script from top to bottom, except for definitions that were already used */
    public void interpret(List<Statement> statements, String path) {
        environment = script(path);
        initializers.clear(); // a script that failed while loading leaves its own behind
        for (Statement statement : statements) {
            if (statement instanceof VisibleElement definition) environment.find(AstUtils.definitionKey(definition));
            else if (statement != null) execute(statement);
        }
        List.copyOf(initializers).forEach(Runnable::run);
    }

    public Environment getEnvironment() {
        return environment;
    }

    public DiagnosticReporter getReporter() {
        return reporter;
    }

    public java.util.Collection<TVScriptNativeFunction> getNativeFunctions() {
        return environment.getNativeFunctions();
    }

    Object toNativeValue(Object value) {
        if (value instanceof TVScriptInstance instance && instance.getNativeObject() != null) {
            return instance.getNativeObject();
        }
        return value;
    }

    Object toScriptValue(Object value) {
        if (value == null || value instanceof TVScriptInstance) {
            return value;
        }
        if (value instanceof Integer || value instanceof Short || value instanceof Byte) return ((Number) value).longValue();
        if (value instanceof Float number) return number.doubleValue();

        TVScriptClass nativeClass = findTVScriptClassForNativeValue(value);
        if (nativeClass != null) {
            return nativeClass.wrapNativeInstance(value, this);
        }

        return value;
    }

    private TVScriptClass findTVScriptClassForNativeValue(Object value) {
        for (NativeClass nativeClass : environment.getNativeClasses()) {
            if (!nativeClass.javaClass().isInstance(value)) continue;
            if (findType(nativeClass.scriptName()) instanceof TVScriptClass own && own.nativeClass == nativeClass && !undeclaredNativeClasses.containsValue(own)) return own;
            // the declaration of another script can have methods that the value is expected to have there
            for (ScriptEnvironment script : List.copyOf(scripts.values())) {
                if (script.get(nativeClass.scriptName()) instanceof TVScriptClass declared && declared.nativeClass == nativeClass) return declared;
            }
            return undeclaredNativeClass(nativeClass);
        }
        return null;
    }

    private TVScriptClass undeclaredNativeClass(NativeClass nativeClass) {
        return undeclaredNativeClasses.computeIfAbsent(nativeClass, key -> {
            TVScriptClass klass = new TVScriptClass(nativeClass.scriptName(), null, List.of(), List.of(), Map.of(), Map.of(), List.of(), Map.of(), false, nativeClass);
            klass.scope = new Environment(environment.script());
            return klass;
        });
    }

    /** The class, type or trait with a name, or null. Locals can have the same name, so it's looked up from the script instead of the scope */
    Object findType(String name) {
        Object type = environment.script().get(name);
        NativeClass nativeClass = type == null ? environment.getNativeClass(name) : null;
        return nativeClass == null ? type : undeclaredNativeClass(nativeClass);
    }

    EventDefinition findEvent(Token name) {
        if (environment.script().get(AstUtils.eventKey(name.lexeme())) instanceof EventDefinition event) return event;
        throw new RuntimeError(name, "Unknown event '" + name.lexeme() + "'.");
    }

    /** The values of arguments by parameter name, or by "$0", "$1", ... for ones passed by position */
    Map<String, Object> evaluateArguments(List<Expression.Argument> arguments) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (Expression.Argument argument : arguments) {
            values.put(argument.isNamed() ? argument.name().lexeme() : "$" + values.size(), evaluate(argument.value()));
        }
        return values;
    }

    public Object evaluate(Expression expression) {
        if (expression == null) return null;
        Object value = expression.accept(expressionInterpreter);
        return value instanceof Long number && decimals.contains(expression) ? (Object) number.doubleValue() : value;
    }

    public Object evaluate(Expression expression, Environment env) {
        return in(env, () -> evaluate(expression));
    }

    <T> T in(Environment scope, Supplier<T> action) {
        Environment previous = environment;
        environment = scope;
        try {
            return action.get();
        } finally {
            environment = previous;
        }
    }

    void execute(Statement stmt) {
        if (stmt == null) return;
        stmt.accept(statementInterpreter);
    }

    Object tryEvaluateOverloadedBinary(Token operator, Object left, Object right) {
        if (!isTypeInstance(left) && !isTypeInstance(right)) {
            return NO_OPERATOR_OVERLOAD;
        }

        String operatorName = switch (operator.type()) {
            case PLUS -> "add";
            case MINUS -> "subtract";
            case STAR -> "multiply";
            case SLASH -> "divide";
            case PERCENT -> "modulo";
            case GREATER, GREATER_EQUAL, LESS, LESS_EQUAL, EQUAL_EQUAL, BANG_EQUAL -> "compare";
            default -> null;
        };

        if (operatorName == null) {
            return NO_OPERATOR_OVERLOAD;
        }

        TVScriptFunction function = findOperatorFunction(operator, left, right, operatorName);
        if (function == null) {
            if (operatorName.equals("compare")) {
                if (operator.type() == TokenType.EQUAL_EQUAL || operator.type() == TokenType.BANG_EQUAL) return NO_OPERATOR_OVERLOAD;
                throw missingOperatorError(operator, "comparison", left, right);
            }
            throw missingOperatorError(operator, operatorName, left, right);
        }

        Object result = function.call(this, buildOperatorArguments(function, left, right), operator);
        if (operatorName.equals("compare")) {
            if (!(result instanceof Number compareValue)) {
                throw new RuntimeError(operator, "Operator compare must return decimal.");
            }
            return evaluateComparisonResult(operator, compareValue.doubleValue());
        }
        return result;
    }

    Object tryEvaluateOverloadedUnary(Token operator, Object right) {
        if (!isTypeInstance(right) || operator.type() != TokenType.MINUS) {
            return NO_OPERATOR_OVERLOAD;
        }

        TVScriptClass owner = ((TVScriptInstance) right).getType();
        TVScriptFunction function = owner.findOperator("negative", null, right, this);
        if (function == null) {
            throw missingOperatorError(operator, "negative", null, right);
        }
        return function.call(this, buildOperatorArguments(function, null, right), operator);
    }

    private TVScriptFunction findOperatorFunction(Token operator, Object left, Object right, String operatorName) {
        if (left instanceof TVScriptInstance leftInstance && leftInstance.getType().isType) {
            TVScriptFunction function = leftInstance.getType().findOperator(operatorName, left, right, this);
            if (function != null) {
                return function;
            }
        }
        if (right instanceof TVScriptInstance rightInstance && rightInstance.getType().isType) {
            return rightInstance.getType().findOperator(operatorName, left, right, this);
        }
        return null;
    }

    private Map<String, Object> buildOperatorArguments(TVScriptFunction function, Object left, Object right) {
        Map<String, Object> arguments = new LinkedHashMap<>();
        List<Statement.FunctionStatement.Parameter> parameters = function.parameters();
        if (parameters.size() == 1) {
            arguments.put(parameters.get(0).name().lexeme(), right);
        } else {
            arguments.put(parameters.get(0).name().lexeme(), left);
            arguments.put(parameters.get(1).name().lexeme(), right);
        }
        return arguments;
    }

    private RuntimeError missingOperatorError(Token operator, String operatorName, Object left, Object right) {
        return new RuntimeError(operator,
                "no operator overload defined for \"" + operatorName + "\" between " +
                        runtimeTypeName(left) + " and " + runtimeTypeName(right));
    }

    public String runtimeTypeName(Object value) {
        if (value instanceof TVScriptInstance instance) {
            return instance.getType().name;
        }
        if (value instanceof EnumValue enumValue) return enumValue.type().name();
        if (value instanceof Long) return "integer";
        if (value instanceof Double) return "decimal";
        if (value instanceof Boolean) return "boolean";
        if (value instanceof String) return "string";
        if (value == null) return "none";
        return value.getClass().getSimpleName().toLowerCase();
    }

    boolean isTypeInstance(Object value) {
        return value instanceof TVScriptInstance instance && instance.getType().isType;
    }

    boolean evaluateComparisonResult(Token operator, double compareValue) {
        return switch (operator.type()) {
            case EQUAL_EQUAL -> compareValue == 0;
            case BANG_EQUAL -> compareValue != 0;
            case LESS -> compareValue < 0;
            case LESS_EQUAL -> compareValue <= 0;
            case GREATER -> compareValue > 0;
            case GREATER_EQUAL -> compareValue >= 0;
            default -> throw new RuntimeError(operator, "Unsupported comparison operator.");
        };
    }

    // What 'is' checks. Unlike a variable of the type, none isn't an instance of it
    boolean isInstance(Object value, Token type) {
        return value == null ? type.type() == TokenType.NONE : matchesTypeName(value, type.lexeme());
    }

    // Fits a value to the type it's stored as: integers become decimals, and collections remember the types of their elements. The scope
    // is where the type was written, as its name can mean something else in the script that stores the value
    Object convert(Token type, Object value, Token errorToken, Environment scope) {
        if (type.type() == TokenType.TYPE_DECIMAL && value instanceof Long number) return (double) number;
        return in(scope, () -> {
            applyDeclaredCollectionTypes(type, value, errorToken);
            return value;
        });
    }

    /** Fits a value to the element type of the collection it's put in. The checker already did this for classes */
    public Object toElement(String type, Object value, Token errorToken, String expectation) {
        if (type == null) return value;
        if (value != null && BASIC_TYPES.contains(type) && !matchesTypeName(value, type)) {
            throw new RuntimeError(errorToken, expectation + " of type '" + type + "' but found '" + runtimeTypeName(value) + "'.");
        }
        return convertElement(type, value);
    }

    private static final Set<String> BASIC_TYPES = Set.of("integer", "decimal", "boolean", "string", "range");

    private Object convertElement(String type, Object value) {
        if (value == null) return defaultValue(type);
        return type.equals("decimal") && value instanceof Long number ? (Object) (double) number : value;
    }

    /** The value of a field, list element or variable of this type that wasn't given one */
    Object defaultValue(String type) {
        return switch (type) {
            case "integer" -> 0L;
            case "decimal" -> 0.0;
            case "boolean" -> false;
            case "string" -> "";
            default -> findType(type) instanceof TVScriptClass klass && klass.isType ? klass.instantiate(this, Map.of(), null) : null;
        };
    }

    Object initialValue(VarStatement variable, Environment scope) {
        return in(scope, () -> variable.initializer() == null ? defaultValue(variable.type().lexeme())
                : convert(variable.type(), evaluate(variable.initializer()), variable.name(), scope));
    }

    // Every value has these, like Object's in Java. Classes can override them
    TVScriptCallable universalMember(Object value, String name) {
        return switch (name) {
            case "equals" -> new CollectionMethod(name, 1) {
                @Override
                protected Object invoke(Interpreter interpreter, List<Object> arguments, Token callToken) {
                    return isEqual(value, arguments.get(0));
                }
            };
            case "hashCode" -> new CollectionMethod(name, 0) {
                @Override
                protected Object invoke(Interpreter interpreter, List<Object> arguments, Token callToken) {
                    return (long) value.hashCode();
                }
            };
            case "toString" -> new CollectionMethod(name, 0) {
                @Override
                protected Object invoke(Interpreter interpreter, List<Object> arguments, Token callToken) {
                    return stringify(value);
                }
            };
            default -> null;
        };
    }

    void applyDeclaredCollectionTypes(Token declaredType, Object value, Token errorToken) {
        if (value == null) {
            return;
        }

        ParsedRuntimeType parsedType = parseRuntimeType(declaredType.lexeme());

        if (declaredType.type() == TokenType.LIST) {
            if (!(value instanceof TVList list)) {
                throw new RuntimeError(errorToken, "Expected list value for type '" + declaredType.lexeme() + "'.");
            }
            if (!parsedType.arguments().isEmpty()) {
                String elementType = parsedType.arguments().get(0);
                validateExistingListElements(list, elementType, errorToken);
                list.setElementType(elementType);
            }
            return;
        }

        if (declaredType.type() == TokenType.SET) {
            if (!(value instanceof TVSet set)) {
                throw new RuntimeError(errorToken, "Expected set value for type '" + declaredType.lexeme() + "'.");
            }
            if (!parsedType.arguments().isEmpty()) {
                String elementType = parsedType.arguments().get(0);
                validateExistingSetElements(set, elementType, errorToken);
                set.setElementType(elementType);
            }
            return;
        }

        if (declaredType.type() == TokenType.MAP) {
            if (!(value instanceof TVMap map)) {
                throw new RuntimeError(errorToken, "Expected map value for type '" + declaredType.lexeme() + "'.");
            }
            if (parsedType.arguments().size() >= 2) {
                String keyType = parsedType.arguments().get(0);
                String valueType = parsedType.arguments().get(1);
                validateExistingMapEntries(map, keyType, valueType, errorToken);
                map.setTypes(keyType, valueType);
            }
        }
    }

    void preserveCollectionTypeConstraints(Object previousValue, Object newValue, Token errorToken) {
        if (previousValue instanceof TVList previousList && newValue instanceof TVList newList && previousList.elementType() != null) {
            validateExistingListElements(newList, previousList.elementType(), errorToken);
            newList.setElementType(previousList.elementType());
            return;
        }

        if (previousValue instanceof TVSet previousSet && newValue instanceof TVSet newSet && previousSet.elementType() != null) {
            validateExistingSetElements(newSet, previousSet.elementType(), errorToken);
            newSet.setElementType(previousSet.elementType());
            return;
        }

        if (previousValue instanceof TVMap previousMap && newValue instanceof TVMap newMap
                && (previousMap.keyType() != null || previousMap.valueType() != null)) {
            validateExistingMapEntries(newMap, previousMap.keyType(), previousMap.valueType(), errorToken);
            newMap.setTypes(previousMap.keyType(), previousMap.valueType());
        }
    }

    private void validateExistingListElements(TVList list, String elementType, Token token) {
        if (elementType.equals(list.elementType())) return;
        list.values().replaceAll(element -> toElement(elementType, element, token, "List expects elements"));
    }

    private void validateExistingSetElements(TVSet set, String elementType, Token token) {
        if (elementType.equals(set.elementType())) return;
        List<Object> elements = set.values().stream().map(element -> toElement(elementType, element, token, "Set expects elements")).toList();
        set.values().clear();
        set.values().addAll(elements);
    }

    private void validateExistingMapEntries(TVMap map, String keyType, String valueType, Token token) {
        if (keyType.equals(map.keyType()) && valueType.equals(map.valueType())) return;
        Map<Object, Object> entries = new LinkedHashMap<>(map.values());
        map.values().clear();
        entries.forEach((key, value) -> map.values().put(toElement(keyType, key, token, "Map expects keys"), toElement(valueType, value, token, "Map expects values")));
    }

    public boolean matchesTypeName(Object value, String typeName) {
        if (value == null) {
            return true;
        }

        if (typeName.startsWith("(")) return value instanceof TVScriptFunction function ? function.matches(typeName) : value instanceof TVScriptCallable;
        ParsedRuntimeType parsedType = parseRuntimeType(typeName);
        String baseType = parsedType.baseName();

        return switch (baseType) {
            case "integer" -> value instanceof Long;
            case "decimal" -> value instanceof Double || value instanceof Long;
            case "string" -> value instanceof String;
            case "boolean" -> value instanceof Boolean;
            case "none" -> value == null;
            case "object" -> true;
            case "range" -> value instanceof RangeValue;
            case "list" -> {
                if (!(value instanceof TVList list)) {
                    yield false;
                }
                if (parsedType.arguments().isEmpty()) {
                    yield true;
                }
                String elementType = parsedType.arguments().get(0);
                if (list.elementType() != null) {
                    yield list.elementType().equals(elementType);
                }
                boolean valid = true;
                for (Object element : list.values()) {
                    if (element != null && !matchesTypeName(element, elementType)) {
                        valid = false;
                        break;
                    }
                }
                yield valid;
            }
            case "set" -> {
                if (!(value instanceof TVSet set)) {
                    yield false;
                }
                if (parsedType.arguments().isEmpty()) {
                    yield true;
                }
                String elementType = parsedType.arguments().get(0);
                if (set.elementType() != null) {
                    yield set.elementType().equals(elementType);
                }
                boolean valid = true;
                for (Object element : set.values()) {
                    if (element != null && !matchesTypeName(element, elementType)) {
                        valid = false;
                        break;
                    }
                }
                yield valid;
            }
            case "map" -> {
                if (!(value instanceof TVMap map)) {
                    yield false;
                }
                if (parsedType.arguments().size() < 2) {
                    yield true;
                }
                String keyType = parsedType.arguments().get(0);
                String valueType = parsedType.arguments().get(1);
                if (map.keyType() != null && map.valueType() != null) {
                    yield map.keyType().equals(keyType) && map.valueType().equals(valueType);
                }
                boolean valid = true;
                for (Map.Entry<Object, Object> entry : map.values().entrySet()) {
                    if (entry.getKey() != null && !matchesTypeName(entry.getKey(), keyType)) {
                        valid = false;
                        break;
                    }
                    if (entry.getValue() != null && !matchesTypeName(entry.getValue(), valueType)) {
                        valid = false;
                        break;
                    }
                }
                yield valid;
            }
            default -> {
                Object resolvedType = findType(baseType);
                if (resolvedType instanceof TVScriptClass expectedClass) {
                    if (!(value instanceof TVScriptInstance instance)) {
                        yield false;
                    }
                    yield isClassOrSubclass(instance.getType(), expectedClass);
                }

                if (resolvedType instanceof TVScriptTrait expectedTrait) {
                    yield checkHasTrait(value, expectedTrait);
                }

                if (resolvedType instanceof EnumType) yield value instanceof EnumValue enumValue && enumValue.type() == resolvedType;

                yield true; // a generic, whose type isn't known at runtime
            }
        };
    }

    private ParsedRuntimeType parseRuntimeType(String typeName) {
        if (typeName.endsWith("?")) typeName = typeName.substring(0, typeName.length() - 1);
        int angleStart = typeName.indexOf('<');
        int squareStart = typeName.indexOf('[');

        int bracketStart;
        int endIndex;
        if (angleStart >= 0 && typeName.endsWith(">")) {
            bracketStart = angleStart;
            endIndex = typeName.length() - 1;
        } else if (squareStart >= 0 && typeName.endsWith("]")) {
            bracketStart = squareStart;
            endIndex = typeName.length() - 1;
        } else {
            return new ParsedRuntimeType(typeName.trim(), List.of());
        }

        String baseName = typeName.substring(0, bracketStart).trim();
        String argumentsText = typeName.substring(bracketStart + 1, endIndex).trim();
        if (argumentsText.isEmpty()) {
            return new ParsedRuntimeType(baseName, List.of());
        }

        if ("map".equals(baseName)) {
            return new ParsedRuntimeType(baseName, AstUtils.splitTopLevel(argumentsText, '|'));
        }

        return new ParsedRuntimeType(baseName, AstUtils.splitTopLevel(argumentsText, ','));
    }

    boolean isClassOrSubclass(TVScriptClass actual, TVScriptClass expected) {
        if (actual == expected || actual.nativeClass != null && actual.nativeClass == expected.nativeClass) return true;
        if (actual.superclass != null) return isClassOrSubclass(actual.superclass, expected);
        return false;
    }

    boolean checkHasTrait(Object value, TVScriptTrait trait) {
        if (!(value instanceof TVScriptInstance)) return false;
        TVScriptClass klass = ((TVScriptInstance) value).getType();
        return hasTrait(klass, trait);
    }

    private boolean hasTrait(TVScriptClass klass, TVScriptTrait trait) {
        for (TVScriptTrait t : klass.traits) {
            if (isTraitOrSupertrait(t, trait)) return true;
        }
        if (klass.superclass != null) return hasTrait(klass.superclass, trait);
        return false;
    }

    boolean isTraitOrSupertrait(TVScriptTrait actual, TVScriptTrait expected) {
        if (actual == expected) return true;
        for (TVScriptTrait t : actual.supertraits) {
            if (isTraitOrSupertrait(t, expected)) return true;
        }
        return false;
    }

    boolean matchPattern(Object condition, Object pattern) {
        if (pattern instanceof RangeValue) {
            RangeValue range = (RangeValue) pattern;
            if (condition instanceof Long) {
                long val = (long) condition;
                return val >= range.start() && val <= range.end();
            }
            if (condition instanceof Double) {
                double val = (double) condition;
                return val >= range.start() && val <= range.end();
            }
        }
        return isEqual(condition, pattern);
    }


    public void executeBlock(List<Statement> statements, Environment environment) {
        in(environment, () -> {
            statements.forEach(this::execute);
            return null;
        });
    }

    void executeRangeLoop(ForStatement stmt, Environment previous, RangeValue range) {
        for (long i = range.start(); i <= range.end(); i++) {
            this.environment = new Environment(previous);
            if (stmt.name() != null) {
                this.environment.define(stmt.name(), i, stmt.type().type(), false);
            }

            try {
                execute(stmt.body());
            } catch (ContinueException e) {
                // continue
            } finally {
                this.environment = previous;
            }
        }
    }

    void executeValueLoop(ForStatement stmt, Environment previous, Iterable<?> values) {
        for (Object value : values) {
            this.environment = new Environment(previous);
            if (stmt.name() != null) {
                this.environment.define(stmt.name(), value, stmt.type().type(), false);
            }

            try {
                execute(stmt.body());
            } catch (ContinueException e) {
                // continue
            } finally {
                this.environment = previous;
            }
        }
    }

    void executeMapLoop(ForStatement stmt, Environment previous, Map<Object, Object> values) {
        for (Map.Entry<Object, Object> entry : values.entrySet()) {
            this.environment = new Environment(previous);
            if (stmt.name() != null) {
                this.environment.define(stmt.name(), entry.getKey(), stmt.type().type(), false);
            }
            if (stmt.valueName() != null) {
                this.environment.define(stmt.valueName(), entry.getValue(), stmt.valueType().type(), false);
            }

            try {
                execute(stmt.body());
            } catch (ContinueException e) {
                // continue
            } finally {
                this.environment = previous;
            }
        }
    }

    public List<Object> extractPositionalArguments(Map<String, Object> arguments, Token callToken, String methodName) {
        for (String key : arguments.keySet()) {
            if (!key.startsWith("$")) {
                throw new RuntimeError(callToken, "Method '" + methodName + "' only supports positional arguments.");
            }
        }

        List<Object> positional = new ArrayList<>();
        int index = 0;
        while (arguments.containsKey("$" + index)) {
            positional.add(arguments.get("$" + index));
            index++;
        }

        if (positional.size() != arguments.size()) {
            throw new RuntimeError(callToken, "Invalid argument structure for method '" + methodName + "'.");
        }

        return positional;
    }

    Long evaluateOptionalIndex(Token token, Expression expression, boolean disallowNegative) {
        if (expression == null) {
            return null;
        }

        Object value = evaluate(expression);
        if (!(value instanceof Long integer)) {
            throw new RuntimeError(token, "List index must be an integer.");
        }

        if (disallowNegative && integer < 0) {
            throw new RuntimeError(token, "List range bounds must be non-negative.");
        }

        return integer;
    }

    void checkNumberOperand(Token operator, Object operand) {
        if (operand instanceof Long || operand instanceof Double) return;
        throw new RuntimeError(operator, "Operand must be a number.");
    }

    void checkNumberOperands(Token operator, Object left, Object right) {
        if ((left instanceof Long || left instanceof Double) &&
            (right instanceof Long || right instanceof Double)) return;
        throw new RuntimeError(operator, "Operands must be numbers.");
    }

    public boolean isTruthy(Token operator, Object object) {
        if (object instanceof Boolean) return (boolean) object;
        if (operator != null) {
            throw new RuntimeError(operator, "Expected boolean value.");
        }
        // Fallback for internal calls where operator might be null
        return false;
    }

    boolean isEqual(Object a, Object b) {
        if (a instanceof Double && b instanceof Number || a instanceof Number && b instanceof Double) {
            return ((Number) a).doubleValue() == ((Number) b).doubleValue();
        }
        return Objects.equals(a, b);
    }

    public String stringify(Object object) {
        if (object == null) return "none";

        return object.toString();
    }
}
