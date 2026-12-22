package com.terminalvelocitycabbage.tvscript.compilation;

import com.terminalvelocitycabbage.tvscript.analysis.Definitions.Definition;
import com.terminalvelocitycabbage.tvscript.analysis.Definitions.Script;
import com.terminalvelocitycabbage.tvscript.analysis.Type;
import com.terminalvelocitycabbage.tvscript.analysis.Type.Basic;
import com.terminalvelocitycabbage.tvscript.analysis.TypeChecker;
import com.terminalvelocitycabbage.tvscript.analysis.TypeChecker.Constructor;
import com.terminalvelocitycabbage.tvscript.analysis.TypeChecker.Local;
import com.terminalvelocitycabbage.tvscript.analysis.TypeChecker.Member;
import com.terminalvelocitycabbage.tvscript.analysis.TypeChecker.Operator;
import com.terminalvelocitycabbage.tvscript.analysis.TypeChecker.Passed;
import com.terminalvelocitycabbage.tvscript.ast.Expression;
import com.terminalvelocitycabbage.tvscript.ast.Expression.*;
import com.terminalvelocitycabbage.tvscript.ast.Statement;
import com.terminalvelocitycabbage.tvscript.ast.Statement.*;
import com.terminalvelocitycabbage.tvscript.errors.CompileError;
import com.terminalvelocitycabbage.tvscript.execution.NativeClass;
import com.terminalvelocitycabbage.tvscript.execution.TVScriptNativeFunction;
import com.terminalvelocitycabbage.tvscript.parsing.Token;
import com.terminalvelocitycabbage.tvscript.parsing.TokenType;
import com.terminalvelocitycabbage.tvscript.runtime.ScriptFunction;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Writes the expressions of a script as Java. The checker already made sure that they're correct, so nothing is checked again.
 */
abstract class ExpressionGenerator {

    /**
     * The function being written: what 'this' is in it, the class that's of (functions inside of it have a Java 'this' of their own), and
     * what it returns, with void as the Java type for nothing
     */
    record Scope(String self, String selfClass, Type returnType, String javaReturnType) {}

    /** A field the class of the script needs for its code, such as a native method it calls */
    record Constant(String name, String javaType, String value) {}

    final TypeChecker checker;
    final Names names;
    final Script script;
    final Map<String, Constant> constants = new LinkedHashMap<>();
    Scope scope = new Scope(null, null, Basic.NONE, "void");
    /** Statements that have to run before the expression statement being written */
    List<String> before = new ArrayList<>();

    private final Map<Local, String> localNames = new IdentityHashMap<>();
    private final Map<Expression, Code> known = new IdentityHashMap<>(); // expressions that were already evaluated into a variable
    private int temporaries;

    ExpressionGenerator(TypeChecker checker, Names names, Script script) {
        this.checker = checker;
        this.names = names;
        this.script = script;
    }

    /** Writes the body of a function up to its last }, with a return at its end if Java needs one */
    abstract void writeBody(JavaWriter out, Statement body);

    /** The line of the script being written */
    abstract int currentLine();

    // ---- helpers

    static CompileError unsupported(Token token, String what) {
        return new CompileError(token, what + " can't be compiled to Java yet. It only works in the interpreter.");
    }

    static CompileError unknownType(Token token) {
        return new CompileError(token, "The type of this isn't known, so it can't be compiled to Java. Say what it is with 'as', or give the variable or collection it's from a type.");
    }

    String temporary(String name) {
        return name + "$" + ++temporaries;
    }

    String javaType(Type type) {
        return names.type(type, script);
    }

    String returnType(Type type) {
        return type == Basic.NONE ? "void" : javaType(type);
    }

    private static String elementName(Type type) {
        return type == Basic.UNKNOWN ? "null" : quote(type.toString());
    }

    static String quote(String text) {
        StringBuilder quoted = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            if (c == '"' || c == '\\') quoted.append('\\').append(c);
            else if (c < ' ') quoted.append(String.format("\\%03o", (int) c));
            else if (c > '~') quoted.append(String.format("\\u%04x", (int) c));
            else quoted.append(c);
        }
        return quoted.append('"').toString();
    }

    static Code code(String text, String javaType, Type type) {
        return new Code(text, javaType, type);
    }

    private static String join(List<Code> values) {
        return values.stream().map(Code::bare).collect(Collectors.joining(", "));
    }

    private static boolean isUnknown(Type type) {
        return Type.present(type) instanceof Type.Collection collection && collection.elements().contains(Basic.UNKNOWN);
    }

    private static boolean isMap(Type type) {
        return type instanceof Type.Collection collection && collection.kind().equals("map");
    }

    private static boolean isType(Type type) {
        return type instanceof Type.Named named && named.definition().statement instanceof TypeStatement;
    }

    /** A value as another type it fits, such as an integer as a decimal, or an element of a list as what it is */
    Code convert(Code value, Type target) {
        if (value.javaType().equals("void")) value = let(List.of(value.text() + ";"), code("null", "Object", Basic.NONE));
        String java = javaType(target);
        Type goal = Type.present(target);
        Type from = Type.present(value.type());
        Type result = target == Basic.UNKNOWN ? value.type() : target;
        if (value.text().equals("null")) return code("null", java, result);
        if (goal == Basic.DECIMAL && from != Basic.DECIMAL && !value.javaType().equals("double")) {
            Code decimal = !value.javaType().equals("long") ? code("ScriptRuntime.toDecimal(" + value.bare() + ")", "Double", from)
                    : code(value.text().matches("\\d{1,15}L") ? value.text().replace("L", ".0") : "((double) " + value.text() + ")", "double", from);
            return code(decimal.cast(java).text(), java, result);
        }
        if (goal instanceof Type.Collection collection && !isUnknown(goal) && (isUnknown(from) || !(from instanceof Type.Collection))) {
            String elements = collection.elements().stream().map(ExpressionGenerator::elementName).collect(Collectors.joining(", "));
            return code("ScriptRuntime.typed(" + value.cast(java).bare() + ", " + elements + ")", java, result);
        }
        boolean isSubclass = from instanceof Type.Named own && goal instanceof Type.Named other && value.javaType().equals(javaType(from)) && checker.isSubtype(own.definition(), other.definition());
        return code(isSubclass ? value.text() : value.cast(java).text(), java, result);
    }

    Code value(Expression expression) {
        return convert(raw(expression, false), checker.type(expression));
    }

    Code value(Expression expression, Type target) {
        // a new collection only has a type if what it's stored in does
        if (expression instanceof CollectionLiteralExpression collection && isUnknown(target)) return collection(collection, (Type.Collection) Type.present(target));
        return convert(raw(expression, false), target);
    }

    Code condition(Expression expression) {
        return value(expression, Basic.BOOLEAN);
    }

    /** An expression that first runs statements. A switch with a block is the only one Java has */
    private static Code let(List<String> statements, Code value) {
        if (statements.isEmpty()) return value;
        return code("(switch (0) { default -> { " + String.join(" ", statements) + " yield " + value.bare() + "; } })", value.javaType(), value.type());
    }

    /** Like let, but the statements are written before the whole statement if this expression is all of it */
    private Code let(List<String> statements, Code value, boolean isStatement) {
        if (isStatement) {
            before.addAll(statements);
            return value;
        }
        return let(statements, value.javaType().equals("void") ? convert(value, Basic.NONE) : value);
    }

    /** Stores a value in a variable, unless it can be used several times as it is */
    Code bind(Code value, List<String> statements) {
        return value.isName() ? value : bind("value", value, statements);
    }

    private Code bind(String name, Code value, List<String> statements) {
        name = temporary(name);
        statements.add(value.javaType() + " " + name + " = " + value.bare() + ";");
        return code(name, value.javaType(), value.type());
    }

    // ---- local variables

    /** The statement that defines a variable. If functions inside of this one see it change it's in an array, as Java can't do that */
    String define(Token token, Code value) {
        Local local = checker.local(token);
        localNames.put(local, names.of(token.lexeme()));
        return define(local, convert(value, local.type));
    }

    private String define(Local local, Code value) {
        String type = javaType(local.type);
        return local.isShared() ? type + "[] " + localNames.get(local) + " = {" + value.bare() + "};" : type + " " + localNames.get(local) + " = " + value.bare() + ";";
    }

    /** For a variable that already exists in Java, such as a parameter */
    void name(Token token, String name) {
        localNames.put(checker.local(token), name);
    }

    private Code variable(Local local) {
        return code(localNames.get(local) + (local.isShared() ? "[0]" : ""), javaType(local.type), local.type);
    }

    // ---- top-level variables and shared fields

    /** Whether it doesn't matter when a value is set, so that it can be when its class loads. Others are when they're first used, see ScriptGenerator */
    private static boolean isSimple(Expression value) {
        return switch (value) {
            case LiteralExpression literal -> true;
            case UnaryExpression minus -> minus.operator().type() == TokenType.MINUS && minus.right() instanceof LiteralExpression;
            case CollectionLiteralExpression collection -> collection.size() == null && collection.elements().stream().allMatch(ExpressionGenerator::isSimple)
                    && collection.entries().stream().allMatch(entry -> isSimple(entry.key()) && isSimple(entry.value()));
            default -> false;
        };
    }

    static boolean isSimple(VarStatement variable, Type type) {
        return variable.initializer() == null ? !isType(type) : isSimple(variable.initializer());
    }

    static String holderName(VarStatement variable) {
        return variable.name().lexeme() + "$holder";
    }

    private Code field(String owner, VarStatement field, Type type) {
        return code(owner + "." + (isSimple(field, type) ? names.of(field.name().lexeme()) : holderName(field) + ".value"), javaType(type), type);
    }

    private String classOf(Script other) {
        return other == script ? names.classOf(script) : names.fullClassOf(other);
    }

    private Code topLevel(Definition definition) {
        VarStatement variable = (VarStatement) definition.statement;
        return field(classOf(definition.script), variable, checker.variableType(variable, definition.script, null));
    }

    private Code sharedField(Member member) {
        return field(names.of(member.owner(), script), member.field(), checker.variableType(member.field(), member.owner().script, member.owner()));
    }

    /** The value of a variable or field that wasn't given one */
    Code initial(Type type) {
        String text = switch (type) {
            case Basic basic when basic == Basic.INTEGER -> "0L";
            case Basic basic when basic == Basic.DECIMAL -> "0.0";
            case Basic basic when basic == Basic.BOOLEAN -> "false";
            case Basic basic when basic == Basic.STRING -> "\"\"";
            case Type.Named named when isType(type) -> javaType(type) + ".default$()";
            default -> "null";
        };
        return code(text, javaType(type), type);
    }

    Code initialValue(VarStatement field, Script from, Definition owner) {
        Type type = checker.variableType(field, from, owner);
        return field.initializer() == null ? initial(type) : value(field.initializer(), type);
    }

    // ---- expressions

    /** Java can know less about the result than its type says, see Code. If nothing uses it, it can also be missing, with void as its Java type */
    Code raw(Expression expression, boolean isStatement) {
        Code result = known.get(expression);
        if (result != null) return result;
        Type type = checker.type(expression);
        return switch (expression) {
            case GroupingExpression group -> raw(group.expression(), isStatement);
            case LiteralExpression literal -> literal(literal.value());
            case InterpolationExpression text -> interpolation(text);
            case VariableExpression variable -> checker.target(variable) instanceof Local local ? variable(local) : definition((Definition) checker.target(variable));
            case UnaryExpression unary -> unary(unary);
            case BinaryExpression binary -> binary(binary);
            case LogicalExpression logical -> logical(logical);
            case TernaryExpression ternary -> code("(" + condition(ternary.condition()).text() + " ? " + value(ternary.thenBranch(), type).text() + " : "
                    + value(ternary.elseBranch(), type).text() + ")", javaType(type), type);
            case PresentExpression present -> {
                Code value = raw(present.value(), false);
                yield code(value.isPrimitive() ? "true" : "(" + value.text() + " != null)", "boolean", Basic.BOOLEAN);
            }
            case SafeExpression safe -> {
                String test = safeTest(safe);
                yield code("(" + test + " ? " + value(safe.access(), type).text() + " : null)", javaType(type), type);
            }
            case RangeExpression range -> code("new RangeValue(" + start(range).bare() + ", " + end(range).bare() + ")", "RangeValue", Basic.RANGE);
            case MatchExpression match -> match(match, type);
            case TypeBinaryExpression test -> typeTest(test);
            case ThisExpression self -> code(scope.self(), scope.selfClass(), type);
            case FunctionExpression function -> storedFunction(null, (Type.Function) type, function.parameters(), function.body());
            case CollectionLiteralExpression collection -> collection(collection, (Type.Collection) type);
            case IndexExpression index -> index(index);
            case IndexSetExpression index -> setIndex(index, isStatement);
            case SliceExpression slice -> {
                boolean isExclusive = slice.end() instanceof BinaryExpression end && end.operator().lexeme().equals("..<");
                yield code(value(slice.object()).text() + ".slice(" + bound(slice.start()) + ", " + bound(slice.end()) + ", " + isExclusive + ")", "TVList", checker.type(slice.object()));
            }
            case AssignExpression assignment -> {
                Code target = checker.target(assignment) instanceof Local local ? variable(local) : topLevel((Definition) checker.target(assignment));
                yield assign(target, assignment.value());
            }
            case CompoundAssignExpression assignment -> compoundAssign(assignment, isStatement);
            case SetExpression set -> set(set, isStatement);
            case GetExpression get -> get(get);
            case CallExpression call -> call(call, isStatement);
            case NewExpression creation -> create(creation, isStatement);
            case NativeExpression function -> functionValue(function.name().lexeme(), (Type.Function) type, null,
                    values -> nativeFunction(function.name().lexeme(), values, ((Type.Function) type).returnType()), "native " + function.name().lexeme());
            case SuperExpression parent -> throw unsupported(parent.keyword(), "A method of 'super' as a value");
            default -> throw new IllegalStateException("No Java for " + expression);
        };
    }

    private static Code literal(Object value) {
        return switch (value) {
            case null -> code("null", "Object", Basic.NONE);
            case Long number -> code(number + "L", "long", Basic.INTEGER);
            case Double number -> code(number.toString(), "double", Basic.DECIMAL);
            case Boolean bool -> code(bool.toString(), "boolean", Basic.BOOLEAN);
            default -> code(quote((String) value), "String", Basic.STRING);
        };
    }

    /** A value to write as text. Java only writes the ones that can't be none the way scripts do */
    Code text(Expression expression) {
        Code value = raw(expression, false);
        if (value.javaType().equals("void")) value = convert(value, Basic.NONE);
        boolean isSame = value.isPrimitive() || value.type() == Basic.STRING && value.javaType().equals("String");
        return isSame ? value : code("ScriptRuntime.text(" + value.bare() + ")", "String", Basic.STRING);
    }

    private Code interpolation(InterpolationExpression expression) {
        List<Code> parts = expression.expressions().stream().map(this::text).toList();
        String text = parts.stream().map(Code::text).collect(Collectors.joining(" + "));
        boolean isText = parts.stream().limit(2).anyMatch(part -> part.javaType().equals("String")); // or Java would add the first two as numbers
        return code("(" + (isText ? text : text.isEmpty() ? "\"\"" : "\"\" + " + text) + ")", "String", Basic.STRING);
    }

    private Code unary(UnaryExpression expression) {
        if (expression.operator().type() == TokenType.BANG) return code("(!" + condition(expression.right()).text() + ")", "boolean", Basic.BOOLEAN);
        if (checker.target(expression) instanceof Operator operator) return operator(operator, List.of(expression.right()));
        Code value = value(expression.right());
        return value.isPrimitive() ? code("(-" + value.text() + ")", value.javaType(), value.type()) : code("ScriptRuntime.calculate(0L, '-', " + value.bare() + ")", "Object", Basic.UNKNOWN);
    }

    /** The name of the Java method for an operator. A type can have several for the same one */
    static String operatorName(TypeStatement type, FunctionStatement operator) {
        return operator.name().lexeme() + "$" + IntStream.range(0, type.operators().size()).filter(i -> type.operators().get(i) == operator).findFirst().orElseThrow();
    }

    private Code operator(Operator operator, List<Expression> operands) {
        List<Type.Parameter> parameters = checker.functionType(operator.function(), operator.owner().script, TypeChecker.generics(operator.owner())).parameters();
        List<Code> values = IntStream.range(0, operands.size()).mapToObj(i -> value(operands.get(i), parameters.get(i).type())).toList();
        return code(names.of(operator.owner(), script) + "." + operatorName((TypeStatement) operator.owner().statement, operator.function()) + "(" + join(values) + ")",
                javaType(operator.result()), operator.result());
    }

    private Code binary(BinaryExpression expression) {
        TokenType type = expression.operator().type();
        String symbol = switch (type) {
            case PLUS -> "+";
            case MINUS -> "-";
            case STAR -> "*";
            case SLASH -> "/";
            case PERCENT -> "%";
            case GREATER -> ">";
            case GREATER_EQUAL -> ">=";
            case LESS -> "<";
            case LESS_EQUAL -> "<=";
            case EQUAL_EQUAL -> "==";
            case BANG_EQUAL -> "!=";
            case BITAND -> "&";
            case BITOR -> "|";
            case BITXOR -> "^";
            case SHIFTLEFT -> "<<";
            case SHIFTRIGHT -> ">>";
            default -> throw new IllegalStateException("No Java for " + type);
        };
        boolean isEquality = type == TokenType.EQUAL_EQUAL || type == TokenType.BANG_EQUAL;
        boolean isBitwise = List.of("&", "|", "^", "<<", ">>").contains(symbol);
        boolean isComparison = isEquality || !isBitwise && "<=>=".contains(symbol);
        if (checker.target(expression) instanceof Operator operator) {
            Code result = operator(operator, List.of(expression.left(), expression.right()));
            return isComparison ? code("(" + result.text() + " " + symbol + " 0)", "boolean", Basic.BOOLEAN) : result;
        }
        Code left = isBitwise ? value(expression.left(), Basic.INTEGER) : value(expression.left());
        Code right = isBitwise ? value(expression.right(), Basic.INTEGER) : value(expression.right());
        if (isEquality) return equality(left, right, type == TokenType.EQUAL_EQUAL);
        if (!left.isPrimitive() || !right.isPrimitive()) {
            return isComparison ? code("(ScriptRuntime.compare(" + left.bare() + ", " + right.bare() + ") " + symbol + " 0)", "boolean", Basic.BOOLEAN)
                    : code("ScriptRuntime.calculate(" + left.bare() + ", '" + symbol + "', " + right.bare() + ")", "Object", Basic.UNKNOWN);
        }
        Type result = isComparison ? Basic.BOOLEAN : left.type() == Basic.DECIMAL || right.type() == Basic.DECIMAL ? Basic.DECIMAL : Basic.INTEGER;
        boolean canFail = (type == TokenType.SLASH || type == TokenType.PERCENT) && !right.text().matches("[\\d.]*[1-9][\\d.]*L?"); // as it can be 0
        String text = canFail ? "ScriptRuntime." + (type == TokenType.SLASH ? "divide" : "modulo") + "(" + left.bare() + ", " + right.bare() + ")" : "(" + left.text() + " " + symbol + " " + right.text() + ")";
        return code(text, javaType(result), result);
    }

    private static Code equality(Code left, Code right, boolean isEqual) {
        boolean isNone = left.text().equals("null") || right.text().equals("null");
        boolean isEnum = left.type() instanceof Type.Named named && named.definition().statement instanceof EnumStatement;
        boolean isSameKind = left.javaType().equals("boolean") == right.javaType().equals("boolean");
        String text;
        if (left.isPrimitive() ? right.isPrimitive() && isSameKind : !right.isPrimitive() && isNone) {
            text = "(" + left.text() + (isEqual ? " == " : " != ") + right.text() + ")";
        } else {
            boolean isText = left.type() == Basic.STRING && left.javaType().equals("String") && !right.isPrimitive();
            String test = isEnum && right.type().equals(left.type()) ? "(" + left.text() + " == " + right.text() + ")"
                    : isText ? left.text() + ".equals(" + right.bare() + ")" : "ScriptRuntime.equal(" + left.bare() + ", " + right.bare() + ")";
            text = isEqual ? test : "(!" + test + ")";
        }
        return code(text, "boolean", Basic.BOOLEAN);
    }

    private Code logical(LogicalExpression expression) {
        boolean isOr = expression.operator().type() == TokenType.OR;
        if (!checker.optionalOperators().contains(expression)) {
            return code("(" + condition(expression.left()).text() + (isOr ? " || " : " && ") + condition(expression.right()).text() + ")", "boolean", Basic.BOOLEAN);
        }
        Type type = checker.type(expression);
        Code left = value(expression.left());
        if (left.isPrimitive()) return isOr ? convert(left, type) : value(expression.right(), type); // known to not be none
        if (!isOr) return code("(" + left.text() + " != null ? " + value(expression.right(), type).text() + " : null)", javaType(type), type);
        String name = temporary("value");
        Code present = convert(code(name, left.javaType(), Type.present(left.type())), type);
        return code("(" + left.text() + " instanceof " + left.javaType() + " " + name + " ? " + present.text() + " : " + value(expression.right(), type).text() + ")", javaType(type), type);
    }

    /** The condition for what's after ?. to happen. It also gives the object a name for that */
    String safeTest(SafeExpression expression) {
        Local local = checker.local(expression.value());
        Code object = convert(raw(expression.object(), false), new Type.Optional(local.type));
        String name = temporary("value");
        localNames.put(local, name);
        return object.text() + " instanceof " + object.javaType() + " " + name;
    }

    private String bound(Expression expression) {
        return expression == null ? "null" : value(expression, new Type.Optional(Basic.INTEGER)).bare();
    }

    Code start(RangeExpression range) {
        return value(range.start(), Basic.INTEGER);
    }

    /** The last integer in a range */
    Code end(RangeExpression range) {
        Code end = value(range.end(), Basic.INTEGER);
        return range.operator().type() == TokenType.DOT_DOT_LESS ? code("(" + end.text() + " - 1L)", "long", Basic.INTEGER) : end;
    }

    private Code match(MatchExpression expression, Type type) {
        List<String> statements = new ArrayList<>();
        Code value = bind(value(expression.condition()), statements);
        for (MatchExpression.Case matchCase : expression.cases()) {
            statements.add("if (" + matches(value, matchCase.patterns()) + ") yield " + value(matchCase.branch(), type).bare() + ";");
        }
        return let(statements, expression.defaultBranch() != null ? value(expression.defaultBranch(), type)
                : convert(code("ScriptRuntime.throwNoMatch(" + value.text() + ")", "Object", type), type));
    }

    /** Whether one of the patterns of a case fits a value */
    String matches(Code value, List<Expression> patterns) {
        return patterns.stream().map(pattern -> {
            boolean isNumber = value.isPrimitive() && !value.javaType().equals("boolean");
            if (isNumber && pattern instanceof RangeExpression range) return value.text() + " >= " + start(range).text() + " && " + value.text() + " <= " + end(range).text();
            Code other = value(pattern);
            boolean isOnlyKnownLater = other.type() == Basic.RANGE || value.type() == Basic.UNKNOWN || other.type() == Basic.UNKNOWN;
            return isOnlyKnownLater ? "ScriptRuntime.matches(" + value.text() + ", " + other.bare() + ")" : equality(value, other, true).bare();
        }).collect(Collectors.joining(" || "));
    }

    // ---- type checks

    /** Whether a value, which isn't a primitive in Java, is of a type. None only is if the type is none */
    String isInstance(String value, Type type) {
        String object = "((Object) " + value + ") instanceof ";
        return switch (Type.present(type)) {
            case Basic basic -> switch (basic) {
                case INTEGER -> object + "Long";
                case DECIMAL -> "ScriptRuntime.isNumber(" + value + ")";
                case BOOLEAN -> object + "Boolean";
                case STRING -> object + "String";
                case RANGE -> object + "RangeValue";
                case NONE -> value + " == null";
                case OBJECT, UNKNOWN -> value + " != null";
            };
            case Type.Collection collection -> {
                if (isUnknown(collection)) yield object + javaType(collection);
                String elements = collection.elements().stream().map(ExpressionGenerator::elementName).collect(Collectors.joining(", "));
                String tests = collection.elements().stream().map(element -> {
                    String name = temporary("element");
                    return name + " -> " + isInstance(name, element);
                }).collect(Collectors.joining(", "));
                String method = switch (collection.kind()) {
                    case "list" -> "isList";
                    case "set" -> "isSet";
                    default -> "isMap";
                };
                yield "ScriptRuntime." + method + "(" + value + ", " + elements + ", " + tests + ")";
            }
            case Type.Named named -> {
                NativeClass nativeClass = checker.nativeClass(named.definition());
                yield nativeClass != null && !Names.isAccessible(nativeClass.javaClass()) ? nativeClass(nativeClass) + ".javaClass().isInstance(" + value + ")" : object + javaType(named);
            }
            case Type.Function function -> "ScriptRuntime.isFunction(" + value + ", " + quote(parametersText(function)) + ", " + quote(function.returnType().toString()) + ")";
            default -> value + " != null"; // what a generic stands for isn't known anymore
        };
    }

    private Code typeTest(TypeBinaryExpression expression) {
        Type type = (Type) checker.target(expression);
        Code value = value(expression.left());
        if (expression.operator().type() != TokenType.AS) return code("(" + isInstance(value.cast(Code.boxed(value.javaType())).text(), type) + ")", "boolean", Basic.BOOLEAN);
        boolean isCertain = value.type() != Basic.UNKNOWN && !isUnknown(value.type()) && checker.fits(value.type(), type);
        if (isCertain || type instanceof Type.Generic) return convert(value, type);
        List<String> statements = new ArrayList<>();
        Code object = bind(value.cast("Object"), statements);
        boolean isNoneAllowed = initial(type).text().equals("null");
        String test = (isNoneAllowed ? object.text() + " == null || " : "") + isInstance(object.text(), type);
        // integers can be cast to decimals
        Code cast = convert(code(object.text(), object.javaType(), Type.present(type) == Basic.DECIMAL ? Basic.UNKNOWN : object.type()), type);
        Code failure = code("ScriptRuntime.castFailed(" + quote(expression.typeName().lexeme()) + ")", "Object", type).cast(javaType(type));
        return let(statements, code("(" + test + " ? " + cast.text() + " : " + failure.text() + ")", javaType(type), type));
    }

    // ---- collections

    private Code collection(CollectionLiteralExpression expression, Type.Collection type) {
        String java = javaType(type);
        Type first = type.elements().getFirst();
        List<String> arguments = new ArrayList<>(type.elements().stream().map(ExpressionGenerator::elementName).toList());
        if (expression.size() != null) return code("TVList.ofSize(" + arguments.getFirst() + ", " + value(expression.size(), Basic.INTEGER).bare() + ", " + initial(first).bare() + ")", java, type);
        expression.elements().forEach(element -> arguments.add(literalElement(element, first)));
        for (MapEntry entry : expression.entries()) {
            arguments.add(literalElement(entry.key(), first));
            arguments.add(literalElement(entry.value(), type.elements().getLast()));
        }
        return code(java + ".of(" + String.join(", ", arguments) + ")", java, type);
    }

    private String literalElement(Expression expression, Type type) {
        Code value = value(expression, type);
        return value.text().equals("null") ? "(Object) null" : value.bare(); // a single null would be no elements at all
    }

    /** What's put in a collection whose type is only known while the script runs has to fit that. The type is a method that returns it */
    private static Code element(Code collection, String type, Type declared, Code value) {
        return declared == Basic.UNKNOWN ? code("ScriptRuntime.element(" + collection.text() + "." + type + "(), " + value.bare() + ")", "Object", value.type()) : value;
    }

    private Code index(IndexExpression expression) {
        Code object = value(expression.object());
        if (!(object.type() instanceof Type.Collection collection)) throw unknownType(expression.bracket());
        Type element = collection.elements().getLast();
        if (isMap(collection)) return code(object.text() + ".at(" + value(expression.index(), collection.elements().getFirst()).bare() + ")", "Object", element);
        if (checker.type(expression.index()) != Basic.RANGE) return code(object.text() + ".get(" + value(expression.index(), Basic.INTEGER).bare() + ")", "Object", element);
        List<String> statements = new ArrayList<>();
        object = bind(object, statements);
        Code range = bind(value(expression.index()), statements);
        return let(statements, code(object.text() + ".slice(" + range.text() + ".start(), " + range.text() + ".end(), false)", "TVList", collection));
    }

    private Code setIndex(IndexSetExpression expression, boolean isStatement) {
        List<String> statements = new ArrayList<>();
        Code object = value(expression.object());
        if (!(object.type() instanceof Type.Collection collection)) throw unknownType(expression.bracket());
        if (isUnknown(collection)) object = bind(object, statements);
        Type first = collection.elements().getFirst();
        Type last = collection.elements().getLast();
        Code index = isMap(collection) ? element(object, "keyType", first, value(expression.index(), first)) : value(expression.index(), Basic.INTEGER);
        Code value = element(object, isMap(collection) ? "valueType" : "elementType", last, value(expression.value(), last));
        return let(statements, code(object.text() + ".set(" + index.bare() + ", " + value.bare() + ")", "Object", last), isStatement);
    }

    // ---- members

    private Code definition(Definition definition) {
        return switch (definition.statement) {
            case VarStatement variable -> topLevel(definition);
            case FunctionStatement function -> functionValue(definition.name(), checker.functionType(function, definition.script, List.of()), function,
                    values -> callStatic(function, null, definition.script, values, null), "function " + System.identityHashCode(definition));
            default -> code(quote(definition.name()), "Object", Basic.OBJECT); // a class itself can only be written as text
        };
    }

    private Code get(GetExpression expression) {
        Object target = checker.target(expression);
        if (target instanceof Definition definition) return definition(definition);
        if (!(target instanceof Member member)) throw unknownType(expression.name());
        String name = expression.name().lexeme();
        boolean isShared = checker.type(expression.object()) instanceof Type.Reference;
        if (member.isMethod()) return methodValue(expression, member, isShared);
        if (member.owner() == null) return code(value(expression.object()).text() + ".size()", "long", Basic.INTEGER);
        if (member.field() == null) {
            NativeClass nativeClass = checker.nativeClass(member.owner());
            return isShared ? nativeConstant(nativeClass, nativeClass.constants().get(name), member.type())
                    : nativeProperty(nativeClass, nativeClass.properties().get(name), object(expression.object(), member), member.type());
        }
        if (!isShared) return instanceField(object(expression.object(), member), member);
        return member.owner().statement instanceof EnumStatement ? code(names.of(member.owner(), script) + "." + names.of(name), javaType(member.type()), member.type()) : sharedField(member);
    }

    /** A method that isn't called, but stored somewhere */
    private Code methodValue(GetExpression expression, Member member, boolean isShared) {
        String name = expression.name().lexeme();
        List<String> statements = new ArrayList<>();
        // always a new variable, as the object's own can be set to another one later
        Code object = isShared ? null : bind("object", object(expression.object(), member), statements);
        Type.Function type = (Type.Function) checker.type(expression);
        return let(statements, functionValue(name, type, isShared ? member.method() : null, values -> callMember(member, name, object, type.returnType(), values, null), null));
    }

    /** The object a member belongs to, as something Java knows to have that member */
    private Code object(Expression expression, Member member) {
        Code object = value(expression);
        Type type = Type.present(object.type());
        if (member.owner() == null || type instanceof Type.Named) return code(object.text(), object.javaType(), type);
        Type owner = new Type.Named(member.owner(), List.of());
        return code(object.cast(javaType(owner)).text(), javaType(owner), owner);
    }

    private Code instanceField(Code object, Member member) {
        Type type = checker.variableType(member.field(), member.owner().script, member.owner());
        boolean isRecord = member.owner().statement instanceof TypeStatement;
        return code(object.text() + "." + names.of(member.field().name().lexeme()) + (isRecord ? "()" : ""), javaType(type), type);
    }

    private Code assign(Code target, Expression value) {
        return code("(" + target.text() + " = " + value(value, target.type()).bare() + ")", target.javaType(), target.type());
    }

    private Code set(SetExpression expression, boolean isStatement) {
        Object target = checker.target(expression);
        if (target instanceof Definition definition) return assign(topLevel(definition), expression.value());
        if (!(target instanceof Member member)) throw unknownType(expression.name());
        if (member.field() != null) {
            return assign(checker.type(expression.object()) instanceof Type.Reference ? sharedField(member) : instanceField(object(expression.object(), member), member), expression.value());
        }
        NativeClass nativeClass = checker.nativeClass(member.owner());
        NativeClass.PropertyBinding<?> property = nativeClass.properties().get(expression.name().lexeme());
        if (property.isReadOnly()) throw new CompileError(expression.name(), "'" + property.name() + "' can only be read.");
        List<String> statements = new ArrayList<>();
        Code object = object(expression.object(), member);
        Code value = value(expression.value(), member.type());
        if (!isStatement) {
            object = bind(object, statements);
            value = bind(value, statements);
        }
        String setter = switch (property.javaSetter()) {
            case Method method when NativeAccess.isDirect(method) -> object.text() + "." + method.getName() + "(" + NativeAccess.toJava(value, method.getParameterTypes()[0]) + ")";
            case Field field when NativeAccess.isDirect(field) -> object.text() + "." + field.getName() + " = " + NativeAccess.toJava(value, field.getType());
            case null, default -> property(nativeClass, property) + ".set(" + object.bare() + ", " + value.bare() + ")";
        };
        if (isStatement) return code(setter, "void", Basic.NONE);
        statements.add(setter + ";");
        return let(statements, value);
    }

    private Code compoundAssign(CompoundAssignExpression expression, boolean isStatement) {
        Expression target = expression.target();
        // x++ is the same in Java for numbers
        if (expression.returnsOldValue() && target instanceof VariableExpression && raw(target, false).isPrimitive()) {
            Code variable = raw(target, false);
            return code("(" + variable.text() + (expression.operator().type() == TokenType.PLUS ? "++" : "--") + ")", variable.javaType(), variable.type());
        }
        // what the target belongs to is only evaluated once
        List<String> statements = new ArrayList<>();
        List<Expression> evaluated = new ArrayList<>();
        if (target instanceof GetExpression get && checker.target(get) instanceof Member && !(checker.type(get.object()) instanceof Type.Reference)) {
            known.put(get.object(), bind(value(get.object()), statements));
            evaluated.add(get.object());
        } else if (target instanceof IndexExpression index) {
            known.put(index.object(), bind(value(index.object()), statements));
            known.put(index.index(), bind(value(index.index()), statements));
            evaluated.addAll(List.of(index.object(), index.index()));
        }
        Expression assignment = (Expression) checker.target(expression);
        Code result;
        if (expression.returnsOldValue() && !isStatement) {
            Code old = bind("old", value(target), statements);
            known.put(target, old);
            evaluated.add(target);
            statements.add(raw(assignment, true).bare() + ";");
            result = let(statements, old);
        } else {
            result = let(statements, raw(assignment, isStatement), isStatement);
        }
        evaluated.forEach(known::remove);
        return result;
    }

    // ---- calls

    /**
     * The values of arguments by parameter, with null for the ones left out. They're evaluated in the order they're written in, so when that's
     * another one they're stored in variables first
     */
    private Code[] arguments(List<Argument> arguments, int parameters, List<String> statements) {
        Code[] values = new Code[parameters];
        List<Integer> order = arguments.stream().map(argument -> checker.passed(argument).index()).toList();
        boolean isInOrder = order.equals(order.stream().sorted().toList());
        for (Argument argument : arguments) {
            Passed passed = checker.passed(argument);
            Code value = value(argument.value(), passed.type());
            values[passed.index()] = isInOrder || isSimple(argument.value()) ? value : bind("argument", value, statements);
        }
        return values;
    }

    private Code call(CallExpression expression, boolean isStatement) {
        List<String> statements = new ArrayList<>();
        Type result = checker.type(expression);
        Expression callee = expression.callee();
        if (expression.nativeCall() && callee instanceof VariableExpression name) {
            Code[] values = arguments(expression.arguments(), expression.arguments().size(), statements);
            return let(statements, nativeFunction(name.name().lexeme(), values, result), isStatement);
        }
        Object target = checker.target(callee);
        if (target instanceof Definition definition && definition.statement instanceof FunctionStatement function) {
            Code[] values = arguments(expression.arguments(), function.parameters().size(), statements);
            return let(statements, withType(callStatic(function, null, definition.script, values, statements), result), isStatement);
        }
        if (target instanceof Member member && member.isMethod()) {
            int parameters = ((Type.Function) member.type()).parameters().size();
            if (!(callee instanceof GetExpression get)) { // super
                Code[] values = arguments(expression.arguments(), parameters, statements);
                return let(statements, withType(callSuper(member, values, statements), result), isStatement);
            }
            Code object = checker.type(get.object()) instanceof Type.Reference ? null : object(get.object(), member);
            Code[] values = arguments(expression.arguments(), parameters, statements);
            if (object != null && (isUnknown(object.type()) || !statements.isEmpty())) {
                List<String> first = new ArrayList<>(); // the object comes before its arguments
                object = bind(object, first);
                statements.addAll(0, first);
            }
            Code call = callMember(member, get.name().lexeme(), object, result, values, statements);
            return let(statements, call, isStatement);
        }
        if (!(Type.present(checker.type(callee)) instanceof Type.Function type)) throw unknownType(expression.paren());
        checkParameters(type.parameters().size(), expression.paren());
        Code function = value(callee);
        Code[] values = arguments(expression.arguments(), type.parameters().size(), statements);
        if (!statements.isEmpty()) {
            List<String> first = new ArrayList<>();
            function = bind(function, first);
            statements.addAll(0, first);
        }
        String passed = Arrays.stream(values).map(value -> value == null ? "ScriptFunction.MISSING" : value.bare()).collect(Collectors.joining(", "));
        return let(statements, code(function.text() + ".call(" + passed + ")", "Object", result), isStatement);
    }

    private static Code withType(Code value, Type type) {
        return code(value.text(), value.javaType(), type);
    }

    /** What a method looks like in Java, where it has to be the same as the one it overrides */
    record Signature(List<Type> parameters, Type returnType) {}

    Signature signature(FunctionStatement function, Definition owner, Script from) {
        boolean isShared = owner != null && owner.statement instanceof ClassStatement stmt && stmt.staticMethods().stream().anyMatch(method -> method == function);
        if (owner != null && !isShared) {
            for (Type.Named parent : checker.parents(owner)) {
                Member inherited = checker.findMember(parent.definition(), function.name().lexeme(), false);
                if (inherited != null && inherited.method() != null) return signature(inherited.method(), inherited.owner(), inherited.owner().script);
            }
        }
        Type.Function type = checker.functionType(function, from, owner == null ? List.of() : TypeChecker.generics(owner));
        return new Signature(type.parameters().stream().map(Type.Parameter::type).toList(), type.returnType());
    }

    /** Puts in the defaults of parameters without a value. They can use the parameters before them, which are then stored in variables */
    private List<Code> withDefaults(List<FunctionStatement.Parameter> parameters, Code[] values, List<String> statements) {
        List<Code> all = new ArrayList<>(Arrays.asList(values));
        if (!all.contains(null)) return all;
        List<Local> locals = parameters.stream().map(parameter -> checker.local(parameter.name())).toList();
        locals.forEach(local -> localNames.put(local, temporary("parameter")));
        for (int i = 0; i < values.length; i++) {
            all.set(i, values[i] == null ? value(parameters.get(i).defaultValue(), locals.get(i).type) : convert(values[i], locals.get(i).type));
        }
        boolean isUsed = IntStream.range(0, values.length).anyMatch(i -> values[i] == null && locals.stream().anyMatch(local -> all.get(i).text().contains(localNames.get(local))));
        if (!isUsed) return all;
        for (int i = 0; i < values.length; i++) {
            statements.add(define(locals.get(i), all.get(i)));
            all.set(i, variable(locals.get(i)));
        }
        return all;
    }

    // Arguments as the types a Java method has. They can be less specific than in the script
    private String passed(List<Code> values, List<Type> parameters) {
        return join(IntStream.range(0, values.size()).mapToObj(i -> convert(values.get(i), parameters.get(i))).toList());
    }

    /** A call of a function or shared method. The statements can only be null if no argument is missing */
    private Code callStatic(FunctionStatement function, Definition owner, Script from, Code[] values, List<String> statements) {
        Signature signature = signature(function, owner, from);
        String arguments = passed(withDefaults(function.parameters(), values, statements), signature.parameters());
        return code((owner != null ? names.of(owner, script) : classOf(from)) + "." + names.of(function.name().lexeme()) + "(" + arguments + ")", returnType(signature.returnType()), signature.returnType());
    }

    private Code callMember(Member member, String name, Code object, Type result, Code[] values, List<String> statements) {
        if (member.owner() == null) return callBuiltIn(object, name, result, values);
        NativeClass nativeClass = checker.nativeClass(member.owner());
        FunctionStatement method = member.method();
        if (method == null) return nativeMethod(nativeClass, nativeClass.methods().get(name), object, values, result);
        if (object == null) return withType(callStatic(method, member.owner(), member.owner().script, values, statements), result);
        Signature signature = signature(method, member.owner(), member.owner().script);
        String returnType = returnType(signature.returnType());
        if (nativeClass != null) { // added by the script, so it's a static method that gets the object
            String others = passed(withDefaults(method.parameters(), values, statements), signature.parameters());
            return code(names.of(member.owner(), script) + "." + names.of(name) + "(" + object.bare() + (others.isEmpty() ? "" : ", ") + others + ")", returnType, result);
        }
        int missing = IntStream.range(0, values.length).filter(i -> values[i] == null).map(i -> 1 << i).sum();
        // which defaults are used depends on the class of the object
        List<Code> all = IntStream.range(0, values.length).mapToObj(i -> values[i] == null ? placeholder(signature.parameters().get(i)) : values[i]).toList();
        String call = missing == 0 ? names.of(name) + "(" : name + "$default(" + missing + ", ";
        return code(object.text() + "." + call + passed(all, signature.parameters()) + ")", returnType, result);
    }

    Code placeholder(Type type) {
        String java = javaType(type);
        return code(switch (java) {
            case "long" -> "0L";
            case "double" -> "0.0";
            case "boolean" -> "false";
            default -> "null";
        }, java, type);
    }

    private Code callSuper(Member member, Code[] values, List<String> statements) {
        Signature signature = signature(member.method(), member.owner(), member.owner().script);
        String arguments = passed(withDefaults(member.method().parameters(), values, statements), signature.parameters());
        String name = names.of(member.method().name().lexeme());
        String text = TypeChecker.isTrait(member.owner()) ? names.of(member.owner(), script) + "." + name + "$impl(" + scope.self() + (arguments.isEmpty() ? "" : ", ") + arguments + ")"
                : (scope.self().equals("this") ? "" : scope.selfClass() + ".") + "super." + name + "(" + arguments + ")";
        return code(text, returnType(signature.returnType()), signature.returnType());
    }

    // Methods of collections, and the ones every value has
    private Code callBuiltIn(Code object, String name, Type result, Code[] values) {
        switch (name) {
            case "equals" -> { return code("ScriptRuntime.equal(" + object.bare() + ", " + values[0].bare() + ")", "boolean", Basic.BOOLEAN); }
            case "hashCode" -> { return code("ScriptRuntime.hash(" + object.bare() + ")", "long", Basic.INTEGER); }
            case "toString" -> { return code("ScriptRuntime.text(" + object.bare() + ")", "String", Basic.STRING); }
        }
        Type.Collection collection = (Type.Collection) object.type();
        Type first = collection.elements().getFirst();
        Type last = collection.elements().getLast();
        String firstType = isMap(collection) ? "keyType" : "elementType";
        String lastType = isMap(collection) ? "valueType" : "elementType";
        boolean isIndex = collection.kind().equals("list") && (name.equals("remove") || name.equals("insert"));
        Code[] passed = values.clone();
        if (name.equals("containsValue")) passed[0] = element(object, lastType, last, values[0]);
        else if (values.length > 0 && !isIndex) passed[0] = element(object, firstType, first, values[0]);
        if (values.length > 1) passed[1] = element(object, lastType, last, values[1]);
        String method = switch (name) {
            case "keys" -> "keyList";
            case "values" -> "valueList";
            default -> name;
        };
        String java = switch (collection.kind() + "." + name) {
            case "list.contains", "set.contains", "set.remove", "map.containsKey", "map.containsValue" -> "boolean";
            case "list.remove", "list.pop", "map.remove", "map.get" -> "Object";
            case "map.keys", "map.values" -> "TVList";
            default -> "void";
        };
        return code(object.text() + "." + method + "(" + join(List.of(passed)) + ")", java, result);
    }

    /** The arguments for a constructor, with more for Java to tell it apart if others take the same types */
    String constructorArguments(Definition owner, Constructor constructor, List<Argument> arguments, List<String> statements) {
        Code[] values = arguments(arguments, constructor.parameters().size(), statements);
        if (!(constructor.declaration() instanceof FunctionStatement declaration)) return "";
        String passed = passed(withDefaults(declaration.parameters(), values, statements), constructor.parameters().stream().map(Type.Parameter::type).toList());
        int same = sameBefore(owner, declaration);
        return passed + (passed.isEmpty() || same == 0 ? "" : ", ") + String.join(", ", Collections.nCopies(same, "(Void) null"));
    }

    /** How many of the constructors before this one have the same parameters in Java, where names don't tell them apart */
    int sameBefore(Definition owner, FunctionStatement constructor) {
        List<FunctionStatement> all = ((ClassStatement) owner.statement).constructors();
        return (int) all.stream().takeWhile(other -> other != constructor).filter(other -> constructorTypes(owner, other).equals(constructorTypes(owner, constructor))).count();
    }

    private List<String> constructorTypes(Definition owner, FunctionStatement constructor) {
        return checker.functionType(constructor, owner.script, TypeChecker.generics(owner)).parameters().stream().map(parameter -> javaType(parameter.type())).toList();
    }

    /** The values for the fields of a type, event or enum value. Their defaults can't use each other */
    String fieldArguments(List<VarStatement> fields, Script from, Definition owner, List<Argument> arguments, List<String> statements) {
        Code[] values = arguments(arguments, fields.size(), statements);
        return join(IntStream.range(0, values.length).mapToObj(i -> values[i] == null ? initialValue(fields.get(i), from, owner) : convert(values[i], checker.variableType(fields.get(i), from, owner))).toList());
    }

    private Code create(NewExpression expression, boolean isStatement) {
        Type type = checker.type(expression);
        Definition definition = ((Type.Named) type).definition();
        Constructor constructor = (Constructor) checker.target(expression);
        List<String> statements = new ArrayList<>();
        NativeClass nativeClass = checker.nativeClass(definition);
        if (nativeClass != null) {
            Code[] values = arguments(expression.arguments(), constructor.parameters().size(), statements);
            return let(statements, nativeConstructor(nativeClass, (NativeClass.ConstructorBinding<?>) constructor.declaration(), values, type), isStatement);
        }
        String arguments = definition.statement instanceof TypeStatement stmt ? fieldArguments(stmt.fields(), definition.script, definition, expression.arguments(), statements)
                : constructorArguments(definition, constructor, expression.arguments(), statements);
        return let(statements, code("new " + javaType(type) + "(" + arguments + ")", javaType(type), type), isStatement);
    }

    // ---- functions as values

    private static String parametersText(Type.Function function) {
        return function.parameters().stream().map(parameter -> parameter.type() + (parameter.name() == null ? "" : " " + parameter.name())).collect(Collectors.joining(", "));
    }

    private static void checkParameters(int count, Token token) {
        if (count > ScriptFunction.MAX_PARAMETERS) throw unsupported(token, "A stored function with more than " + ScriptFunction.MAX_PARAMETERS + " parameters");
    }

    private JavaWriter openFunction(Type.Function type, String name, List<String> arguments) {
        JavaWriter out = new JavaWriter(currentLine());
        out.open("new ScriptFunction(" + quote(parametersText(type)) + ", " + quote(type.returnType().toString()) + ", " + (name == null ? "null" : quote(name)) + ")");
        out.open("@Override public Object call(" + arguments.stream().map(argument -> "Object " + argument).collect(Collectors.joining(", ")) + ")");
        return out;
    }

    // An argument of a stored function, whose default can use the ones before it
    private Code argument(String argument, FunctionStatement.Parameter parameter) {
        Type type = checker.local(parameter.name()).type;
        Code value = convert(code(argument, "Object", type), type);
        return parameter.defaultValue() == null ? value
                : code("(" + argument + " == ScriptFunction.MISSING ? " + value(parameter.defaultValue(), type).text() + " : " + value.text() + ")", value.javaType(), type);
    }

    /**
     * A value that calls something with a name. The declaration is only needed for parameters with defaults. With a key there's only one of this
     * value, so that it equals itself
     */
    private Code functionValue(String name, Type.Function type, FunctionStatement declaration, Function<Code[], Code> call, String key) {
        Token token = new Token(TokenType.IDENTIFIER, name, null, currentLine());
        checkParameters(type.parameters().size(), token);
        boolean hasDefaults = type.parameters().stream().anyMatch(Type.Parameter::isOptional);
        if (hasDefaults && declaration == null) throw unsupported(token, "Storing a method that has parameters with defaults");
        List<String> arguments = type.parameters().stream().map(parameter -> temporary("argument")).toList();
        JavaWriter out = openFunction(type, name, arguments);
        Code[] values = new Code[arguments.size()];
        for (int i = 0; i < values.length; i++) {
            if (hasDefaults) {
                Local local = checker.local(declaration.parameters().get(i).name());
                Code value = argument(arguments.get(i), declaration.parameters().get(i));
                localNames.put(local, temporary("parameter"));
                out.line(define(local, value));
                values[i] = variable(local);
            } else {
                values[i] = convert(code(arguments.get(i), "Object", type.parameters().get(i).type()), type.parameters().get(i).type());
            }
        }
        Code result = call.apply(values);
        out.line(result.javaType().equals("void") ? result.text() + ";" : "return " + convert(result, type.returnType()).bare() + ";");
        if (result.javaType().equals("void")) out.line("return null;");
        out.close();
        out.close();
        return code(key == null ? out.asExpression() : constant(key, "ScriptFunction", out.asExpression()), "ScriptFunction", type);
    }

    /** A function defined inside of another one */
    Code storedFunction(String name, Type.Function type, List<FunctionStatement.Parameter> parameters, Statement body) {
        if (!parameters.isEmpty()) checkParameters(parameters.size(), parameters.getFirst().name());
        Scope outer = scope;
        scope = new Scope("this".equals(outer.self()) ? outer.selfClass() + ".this" : outer.self(), outer.selfClass(), type.returnType(), "Object");
        List<String> arguments = parameters.stream().map(parameter -> temporary(parameter.name().lexeme())).toList();
        JavaWriter out = openFunction(type, name, arguments);
        for (int i = 0; i < arguments.size(); i++) out.line(define(parameters.get(i).name(), argument(arguments.get(i), parameters.get(i))));
        writeBody(out, body);
        out.close();
        out.close();
        scope = outer;
        return code(out.asExpression(), "ScriptFunction", type);
    }

    // ---- native code

    /** A field of the script's class for something that's looked up or created once. The key is what tells it apart from others */
    private String constant(String key, String javaType, String value) {
        if (!constants.containsKey(key)) constants.put(key, new Constant(temporary("constant"), javaType, value));
        return names.classOf(script) + "." + constants.get(key).name();
    }

    private static String nativeClass(NativeClass nativeClass) {
        return "ScriptRuntime.nativeClass(" + quote(nativeClass.scriptName()) + ")";
    }

    private String property(NativeClass owner, NativeClass.PropertyBinding<?> property) {
        String lookup = nativeClass(owner) + ".properties().get(" + quote(property.name()) + ")";
        return constant(lookup, "NativeClass.PropertyBinding<?>", lookup);
    }

    private static Code fromBinding(String text, Type type) {
        // a binding can return an integer for a decimal
        return code("ScriptRuntime.fromNative(" + text + ")", "Object", type == Basic.DECIMAL ? Basic.UNKNOWN : type);
    }

    private static String bindingArguments(List<String> parameters, Code[] values) {
        return "ScriptRuntime.arguments(" + IntStream.range(0, values.length).mapToObj(i -> quote(parameters.get(i)) + ", " + values[i].bare()).collect(Collectors.joining(", ")) + ")";
    }

    private Code nativeFunction(String name, Code[] values, Type result) {
        String lookup = "ScriptRuntime.nativeFunction(" + quote(name) + ")";
        List<String> parameters = checker.nativeFunction(name).parameters().stream().map(TVScriptNativeFunction.Parameter::name).toList();
        return fromBinding(constant(lookup, "TVScriptNativeFunction", lookup) + ".apply(" + bindingArguments(parameters, values) + ")", result);
    }

    private Code nativeConstant(NativeClass owner, NativeClass.ConstantBinding constant, Type type) {
        if (constant.javaField() != null && NativeAccess.isDirect(constant.javaField())) {
            return NativeAccess.fromJava(owner.javaClass().getCanonicalName() + "." + constant.name(), constant.javaField().getType(), type);
        }
        String lookup = "ScriptRuntime.fromNative(" + nativeClass(owner) + ".constants().get(" + quote(constant.name()) + ").value())";
        return code(constant(lookup, "Object", lookup), "Object", type == Basic.DECIMAL ? Basic.UNKNOWN : type);
    }

    private Code nativeProperty(NativeClass owner, NativeClass.PropertyBinding<?> property, Code object, Type type) {
        return switch (property.javaGetter()) {
            case Method method when NativeAccess.isDirect(method) -> NativeAccess.fromJava(object.text() + "." + method.getName() + "()", method.getReturnType(), type);
            case Field field when NativeAccess.isDirect(field) -> NativeAccess.fromJava(object.text() + "." + field.getName(), field.getType(), type);
            case null, default -> fromBinding(property(owner, property) + ".get(" + object.bare() + ")", type);
        };
    }

    private Code nativeMethod(NativeClass owner, NativeClass.MethodBinding<?> method, Code object, Code[] values, Type type) {
        if (method.javaMethod() != null && NativeAccess.isDirect(method.javaMethod())) {
            return NativeAccess.fromJava((object == null ? owner.javaClass().getCanonicalName() : object.text()) + "." + method.name() + "(" + NativeAccess.toJava(values, method.javaMethod()) + ")",
                    method.javaMethod().getReturnType(), type);
        }
        String lookup = nativeClass(owner) + ".methods().get(" + quote(method.name()) + ")";
        List<String> parameters = method.parameters().stream().map(NativeClass.Parameter::name).toList();
        return fromBinding(constant(lookup, "NativeClass.MethodBinding<?>", lookup) + ".invoke(" + (object == null ? "null" : object.bare()) + ", " + bindingArguments(parameters, values) + ")", type);
    }

    private Code nativeConstructor(NativeClass owner, NativeClass.ConstructorBinding<?> constructor, Code[] values, Type type) {
        if (constructor.javaConstructor() != null && NativeAccess.isDirect(constructor.javaConstructor())) {
            return code("new " + owner.javaClass().getCanonicalName() + "(" + NativeAccess.toJava(values, constructor.javaConstructor()) + ")", javaType(type), type);
        }
        String lookup = "ScriptRuntime.constructor(" + quote(owner.scriptName()) + ", " + List.copyOf(owner.constructors()).indexOf(constructor) + ")";
        List<String> parameters = constructor.parameters().stream().map(NativeClass.Parameter::name).toList();
        return code(constant(lookup, "NativeClass.ConstructorBinding<?>", lookup) + ".create(" + bindingArguments(parameters, values) + ")", "Object", type);
    }
}
