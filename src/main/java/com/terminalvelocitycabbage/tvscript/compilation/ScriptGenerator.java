package com.terminalvelocitycabbage.tvscript.compilation;

import com.terminalvelocitycabbage.tvscript.analysis.Definitions.Definition;
import com.terminalvelocitycabbage.tvscript.analysis.Definitions.Script;
import com.terminalvelocitycabbage.tvscript.analysis.Type;
import com.terminalvelocitycabbage.tvscript.analysis.Type.Basic;
import com.terminalvelocitycabbage.tvscript.analysis.TypeChecker;
import com.terminalvelocitycabbage.tvscript.analysis.TypeChecker.Constructor;
import com.terminalvelocitycabbage.tvscript.analysis.TypeChecker.Local;
import com.terminalvelocitycabbage.tvscript.analysis.TypeChecker.Member;
import com.terminalvelocitycabbage.tvscript.ast.Expression;
import com.terminalvelocitycabbage.tvscript.ast.Expression.*;
import com.terminalvelocitycabbage.tvscript.ast.Statement;
import com.terminalvelocitycabbage.tvscript.ast.Statement.*;
import com.terminalvelocitycabbage.tvscript.ast.VisibleElement;
import com.terminalvelocitycabbage.tvscript.errors.CompileError;
import com.terminalvelocitycabbage.tvscript.execution.NativeClass;
import com.terminalvelocitycabbage.tvscript.parsing.Token;

import com.terminalvelocitycabbage.tvscript.util.AstUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Writes a script as a Java class. Everything the script defines is inside of it: functions and variables are static, and classes, traits
 * (interfaces), types (records), enums and events (records) are nested. load() runs the rest, once events$ is set.
 */
final class ScriptGenerator extends ExpressionGenerator {

    private JavaWriter out = new JavaWriter(1);
    private final List<OnStatement> initializers = new ArrayList<>();
    private boolean hasBreak; // of the innermost loop
    private int nesting; // of blocks and functions, with 0 for what load() runs directly

    ScriptGenerator(TypeChecker checker, Names names, Script script) {
        super(checker, names, script);
    }

    @Override
    int currentLine() {
        return out.scriptLine();
    }

    JavaWriter generate() {
        out.line("package " + names.packageOf(script) + ";");
        out.line("");
        for (String imported : List.of("tvevents.Event", "tvevents.EventBus", "tvscript.execution.NativeClass", "tvscript.execution.TVScriptNativeFunction", "tvscript.execution.values.RangeValue",
                "tvscript.execution.values.TVList", "tvscript.execution.values.TVMap", "tvscript.execution.values.TVSet", "tvscript.runtime.ScriptFunction", "tvscript.runtime.ScriptRuntime")) {
            out.line("import com.terminalvelocitycabbage." + imported + ";");
        }
        out.line("");
        out.line("// Generated from " + script.path.replace('\\', '/') + ". Changes to this file are lost");
        out.open("public final class " + names.classOf(script));
        out.line("public static EventBus events$;");
        for (Statement statement : script.statements) {
            if (statement instanceof VisibleElement element) definition(script.definitions.get(AstUtils.definitionKey(element)));
        }
        load();
        constants.values().forEach(constant -> out.line("private static final " + constant.javaType() + " " + constant.name() + " = " + constant.value() + ";"));
        out.close();
        return out;
    }

    private void load() {
        out.line("");
        out.open("public static void load()");
        for (Statement statement : script.statements) {
            if (statement instanceof VarStatement variable) {
                out.at(line(statement));
                if (!isSimple(variable, checker.variableType(variable, script, null))) out.line(holderName(variable) + ".load();");
            } else if (statement != null && !(statement instanceof VisibleElement) && !statement(statement)) {
                break;
            }
        }
        for (int i = 0; i < initializers.size(); i++) out.line("initialized$" + i + "();");
        out.close();
        for (int i = 0; i < initializers.size(); i++) {
            out.at(line(initializers.get(i)));
            out.line("");
            out.open("private static void initialized$" + i + "()");
            writeBody(out, initializers.get(i).body());
            out.close();
        }
    }

    // ---- definitions

    private void definition(Definition definition) {
        out.at(definition.statement.name().line());
        if (!(definition.statement instanceof VarStatement)) out.line("");
        switch (definition.statement) {
            case VarStatement variable -> staticField(variable, null);
            case FunctionStatement function -> staticMethod(function, null);
            case ClassStatement stmt when stmt.isNative() -> addedMembers(definition, stmt);
            case ClassStatement stmt -> classDefinition(definition, stmt);
            case TraitStatement stmt -> trait(definition, stmt);
            case TypeStatement stmt -> type(definition, stmt);
            case EnumStatement stmt -> enumeration(definition, stmt);
            case EventStatement stmt -> {
                if (!stmt.isNative()) out.line("public record " + names.simple(definition) + "(" + components(stmt.fields(), null) + ") implements Event {}");
            }
            default -> {} // constraints only matter to the checker
        }
    }

    private String components(List<VarStatement> fields, Definition owner) {
        return fields.stream().map(field -> javaType(checker.variableType(field, script, owner)) + " " + names.of(field.name().lexeme())).collect(Collectors.joining(", "));
    }

    /** A top-level variable or shared field. If its value isn't simple it gets a class of its own, which Java loads when it's first used, as scripts do */
    private void staticField(VarStatement field, Definition owner) {
        out.at(field.name().line());
        Type type = checker.variableType(field, script, owner);
        String header = "public static " + (field.isConst() ? "final " : "") + javaType(type) + " ";
        Scope outer = scope;
        scope = new Scope(null, null, Basic.NONE, "void");
        if (isSimple(field, type)) {
            out.line(header + names.of(field.name().lexeme()) + " = " + initialValue(field, script, owner).bare() + ";");
        } else {
            out.open("public static final class " + holderName(field));
            out.line(header + "value = " + initialValue(field, script, owner).bare() + ";");
            out.line("static void load() {}");
            out.close();
        }
        scope = outer;
    }

    private void addedMembers(Definition definition, ClassStatement stmt) {
        if (!stmt.traits().isEmpty()) throw unsupported(stmt.traits().getFirst(), "A native class with a trait");
        out.open("public static final class " + names.simple(definition));
        stmt.fields().forEach(field -> staticField(field, definition));
        stmt.staticMethods().forEach(method -> staticMethod(method, definition));
        for (FunctionStatement method : stmt.methods()) {
            // Java only knows the ones of the object itself
            if (List.of("equals", "hashCode", "toString").contains(method.name().lexeme())) throw unsupported(method.name(), "A '" + method.name().lexeme() + "' that's added to a native class");
        }
        String java = Names.of(checker.nativeClass(definition));
        for (FunctionStatement method : stmt.methods()) {
            Signature signature = signature(method, definition, script);
            function("public static " + returnType(signature.returnType()) + " " + names.of(method.name().lexeme()), java + " self$", method, signature,
                    new Scope("self$", java, signature.returnType(), returnType(signature.returnType())));
        }
        out.close();
    }

    private void classDefinition(Definition definition, ClassStatement stmt) {
        Definition superclass = checker.superclass(definition);
        if (superclass != null && checker.nativeClass(superclass) != null) throw new CompileError(stmt.superclass(), "A class can't extend a native one yet.");
        out.open("public static class " + names.simple(definition) + (superclass == null ? "" : " extends " + names.of(superclass, script)) + traits(definition, " implements "));
        for (VarStatement field : stmt.fields()) {
            out.at(field.name().line());
            if (field.isShared()) staticField(field, definition);
            else out.line("public " + javaType(checker.variableType(field, script, definition)) + " " + names.of(field.name().lexeme()) + ";");
        }
        if (stmt.constructors().isEmpty()) {
            out.at(stmt.name().line());
            constructor(definition, stmt, null, superclass);
        }
        stmt.constructors().forEach(constructor -> constructor(definition, stmt, constructor, superclass));
        stmt.staticMethods().forEach(method -> staticMethod(method, definition));
        stmt.methods().forEach(method -> method(definition, method));
        inheritedMethods(definition);
        universalMethods(definition);
        out.close();
    }

    private String traits(Definition definition, String keyword) {
        String traits = checker.parents(definition).stream().map(Type.Named::definition).filter(TypeChecker::isTrait).map(trait -> names.of(trait, script)).collect(Collectors.joining(", "));
        return traits.isEmpty() ? "" : keyword + traits;
    }

    private void trait(Definition definition, TraitStatement stmt) {
        out.open("public interface " + names.simple(definition) + traits(definition, " extends "));
        stmt.fields().forEach(field -> staticField(field, definition));
        stmt.methods().forEach(method -> method(definition, method));
        inheritedMethods(definition);
        out.close();
    }

    private void type(Definition definition, TypeStatement stmt) {
        out.open("public record " + names.simple(definition) + "(" + components(stmt.fields(), definition) + ")" + traits(definition, " implements "));
        out.open("public static " + names.of(definition, script) + " default$()");
        out.line("return new " + names.of(definition, script) + "(" + fieldArguments(stmt.fields(), script, definition, List.of(), new ArrayList<>()) + ");");
        out.close();
        stmt.methods().forEach(method -> method(definition, method));
        for (FunctionStatement operator : stmt.operators()) {
            Type.Function type = checker.functionType(operator, script, TypeChecker.generics(definition));
            Signature signature = new Signature(type.parameters().stream().map(Type.Parameter::type).toList(), type.returnType());
            function("public static " + returnType(signature.returnType()) + " " + operatorName(stmt, operator), "", operator, signature,
                    new Scope(null, null, signature.returnType(), returnType(signature.returnType())));
        }
        inheritedMethods(definition);
        universalMethods(definition);
        out.close();
    }

    private void enumeration(Definition definition, EnumStatement stmt) {
        out.open("public enum " + names.simple(definition));
        for (int i = 0; i < stmt.values().size(); i++) {
            EnumStatement.Value value = stmt.values().get(i);
            out.at(value.name().line());
            List<String> statements = new ArrayList<>();
            String arguments = fieldArguments(stmt.fields(), script, definition, value.arguments(), statements);
            if (!statements.isEmpty()) throw unsupported(value.name(), "An enum value with arguments in another order than its fields");
            out.line(names.of(value.name().lexeme()) + (arguments.isEmpty() ? "" : "(" + arguments + ")") + (i == stmt.values().size() - 1 ? ";" : ","));
        }
        if (stmt.values().isEmpty()) out.line(";");
        out.at(stmt.name().line());
        for (VarStatement field : stmt.fields()) out.line("public final " + javaType(checker.variableType(field, script, definition)) + " " + names.of(field.name().lexeme()) + ";");
        out.open(names.simple(definition) + "(" + components(stmt.fields(), definition) + ")");
        for (VarStatement field : stmt.fields()) out.line("this." + names.of(field.name().lexeme()) + " = " + names.of(field.name().lexeme()) + ";");
        out.close();
        out.close();
    }

    // ---- functions

    /** The parameters of a function in Java. The ones that are something else in its code are converted by the lines this adds to the start of it */
    private List<String> parameters(FunctionStatement function, List<Type> types, List<String> conversions) {
        List<String> parameters = new ArrayList<>();
        for (int i = 0; i < types.size(); i++) {
            Token token = function.parameters().get(i).name();
            Local local = checker.local(token);
            String java = javaType(types.get(i));
            boolean isSame = java.equals(javaType(local.type)) && !local.isShared();
            String name = isSame ? names.of(token.lexeme()) : temporary(token.lexeme());
            if (isSame) name(token, name);
            // where a T was expected, an integer could be passed for a decimal
            else conversions.add(define(token, code(name, java, java.equals("Object") && local.type == Basic.DECIMAL ? Basic.UNKNOWN : local.type)));
            parameters.add(java + " " + name);
        }
        return parameters;
    }

    /** Writes a function with a body. The first parameter is one that the script doesn't have, or empty */
    private void function(String header, String firstParameter, FunctionStatement function, Signature signature, Scope inner) {
        out.at(function.name().line());
        List<String> conversions = new ArrayList<>();
        List<String> parameters = parameters(function, signature.parameters(), conversions);
        if (!firstParameter.isEmpty()) parameters.addFirst(firstParameter);
        Scope outer = scope;
        scope = inner;
        out.open(header + "(" + String.join(", ", parameters) + ")");
        conversions.forEach(out::line);
        writeBody(out, function.body());
        out.close();
        scope = outer;
    }


    private void staticMethod(FunctionStatement function, Definition owner) {
        Signature signature = signature(function, owner, script);
        function("public static " + returnType(signature.returnType()) + " " + names.of(function.name().lexeme()), "", function, signature,
                new Scope(null, null, signature.returnType(), returnType(signature.returnType())));
    }

    private void method(Definition owner, FunctionStatement method) {
        out.at(method.name().line());
        Signature signature = signature(method, owner, script);
        Type returnType = checker.functionType(method, script, TypeChecker.generics(owner)).returnType();
        String java = returnType(signature.returnType());
        String name = names.of(method.name().lexeme());
        String ownerClass = names.of(owner, script);
        if (!TypeChecker.isTrait(owner)) {
            function("public " + java + " " + name, "", method, signature, new Scope("this", ownerClass, returnType, java));
        } else if (method.body() == null) {
            out.line(java + " " + name + "(" + String.join(", ", parameters(method, signature.parameters(), new ArrayList<>())) + ");");
        } else {
            // static, so that Trait.super.method() works everywhere. Java only allows it for the traits a class lists itself
            function("static " + java + " " + name + "$impl", ownerClass + " self$", method, signature, new Scope("self$", ownerClass, returnType, java));
            delegate("default ", method, signature, ownerClass);
        }
        if (method.parameters().stream().anyMatch(parameter -> parameter.defaultValue() != null)) defaults(owner, method, signature, java);
    }

    private void delegate(String modifier, FunctionStatement method, Signature signature, String trait) {
        String name = names.of(method.name().lexeme());
        List<String> parameters = IntStream.range(0, signature.parameters().size()).mapToObj(i -> "argument$" + i).toList();
        out.open(modifier + returnType(signature.returnType()) + " " + name + "(" + IntStream.range(0, parameters.size())
                .mapToObj(i -> javaType(signature.parameters().get(i)) + " " + parameters.get(i)).collect(Collectors.joining(", ")) + ")");
        out.line((signature.returnType() == Basic.NONE ? "" : "return ") + trait + "." + name + "$impl(this" + parameters.stream().map(parameter -> ", " + parameter).collect(Collectors.joining()) + ");");
        out.close();
    }

    /** What's called when arguments are missing. It's a method too, as the defaults are the ones of the class the object is of */
    private void defaults(Definition owner, FunctionStatement method, Signature signature, String java) {
        Scope outer = scope;
        scope = new Scope("this", names.of(owner, script), Basic.NONE, "void");
        List<FunctionStatement.Parameter> parameters = method.parameters();
        List<String> arguments = parameters.stream().map(parameter -> temporary(parameter.name().lexeme())).toList();
        out.open((TypeChecker.isTrait(owner) ? "default " : "public ") + java + " " + method.name().lexeme() + "$default(int missing$" + IntStream.range(0, arguments.size())
                .mapToObj(i -> ", " + javaType(signature.parameters().get(i)) + " " + arguments.get(i)).collect(Collectors.joining()) + ")");
        List<String> passed = new ArrayList<>();
        for (int i = 0; i < arguments.size(); i++) {
            FunctionStatement.Parameter parameter = parameters.get(i);
            Local local = checker.local(parameter.name());
            String signatureType = javaType(signature.parameters().get(i));
            Code value = convert(code(arguments.get(i), signatureType, signatureType.equals("Object") && local.type == Basic.DECIMAL ? Basic.UNKNOWN : local.type), local.type);
            if (parameter.defaultValue() != null) value = code("((missing$ & " + (1 << i) + ") != 0 ? " + value(parameter.defaultValue(), local.type).text() + " : " + value.text() + ")", value.javaType(), local.type);
            out.line(define(parameter.name(), value));
            String variable = names.of(parameter.name().lexeme()) + (local.isShared() ? "[0]" : "");
            passed.add(convert(code(variable, value.javaType(), local.type), signature.parameters().get(i)).bare());
        }
        out.line((java.equals("void") ? "" : "return ") + "this." + names.of(method.name().lexeme()) + "(" + String.join(", ", passed) + ");");
        out.close();
        scope = outer;
    }

    /** Methods that Java can't decide on by itself, because a parent and a trait, or several traits, have one with the same name */
    private void inheritedMethods(Definition definition) {
        Set<String> all = new LinkedHashSet<>();
        checker.parents(definition).forEach(parent -> methodNames(parent.definition(), all));
        for (String name : all) {
            List<Member> found = checker.parents(definition).stream().map(parent -> checker.findMember(parent.definition(), name, false)).filter(member -> member != null && member.method() != null).toList();
            if (found.stream().map(Member::owner).distinct().count() < 2) continue;
            List<Signature> signatures = found.stream().map(member -> signature(member.method(), member.owner(), member.owner().script)).toList();
            if (signatures.stream().map(signature -> signature.parameters().stream().map(this::javaType).toList() + returnType(signature.returnType())).distinct().count() > 1) {
                throw unsupported(definition.statement.name(), "'" + definition.name() + "' has several parents with a different '" + name + "', which");
            }
            Member member = checker.findMember(definition, name, false);
            if (member.owner() == definition || !TypeChecker.isTrait(member.owner())) continue;
            if (!member.isAbstract()) {
                delegate(TypeChecker.isTrait(definition) ? "default " : "public ", member.method(), signatures.getFirst(), names.of(member.owner(), script));
            } else if (TypeChecker.isTrait(definition)) {
                out.line(returnType(signatures.getFirst().returnType()) + " " + names.of(name) + "(" + IntStream.range(0, signatures.getFirst().parameters().size())
                        .mapToObj(i -> javaType(signatures.getFirst().parameters().get(i)) + " argument$" + i).collect(Collectors.joining(", ")) + ");");
            }
        }
    }

    private void methodNames(Definition definition, Set<String> all) {
        TypeChecker.methods(definition, false).forEach(method -> all.add(method.name().lexeme()));
        checker.parents(definition).forEach(parent -> methodNames(parent.definition(), all));
    }

    /** What Java calls to compare, hash and print objects */
    private void universalMethods(Definition definition) {
        out.at(definition.statement.name().line());
        out.line("@Override public String toString() { return " + (hasMethod(definition, "toString") ? "toString$()" : quote(definition.name() + " instance")) + "; }");
        if (hasMethod(definition, "equals")) out.line("@Override public boolean equals(Object other) { return this == other || other != null && equals$(other); }");
        if (hasMethod(definition, "hashCode")) out.line("@Override public int hashCode() { return Long.hashCode(hashCode$()); }");
    }

    private boolean hasMethod(Definition definition, String name) {
        Member member = checker.findMember(definition, name, false);
        return member != null && member.method() != null;
    }

    private void constructor(Definition definition, ClassStatement stmt, FunctionStatement constructor, Definition superclass) {
        Scope outer = scope;
        scope = new Scope("this", names.of(definition, script), Basic.NONE, "void");
        List<String> conversions = new ArrayList<>();
        List<String> parameters = new ArrayList<>();
        if (constructor != null) {
            out.at(constructor.name().line());
            parameters.addAll(parameters(constructor, checker.functionType(constructor, script, TypeChecker.generics(definition)).parameters().stream().map(Type.Parameter::type).toList(), conversions));
            for (int i = 0; i < sameBefore(definition, constructor); i++) parameters.add("Void same$" + i);
        }
        out.open("public " + names.simple(definition) + "(" + String.join(", ", parameters) + ")");
        conversions.forEach(out::line);
        // before super(...), as that can call methods which use them
        for (VarStatement field : stmt.fields()) {
            if (!field.isShared()) out.line("this." + names.of(field.name().lexeme()) + " = " + initialValue(field, script, definition).bare() + ";");
        }
        CallExpression superCall = constructor == null ? null : AstUtils.superConstructorCall(constructor.body());
        if (superclass != null) {
            List<Argument> arguments = superCall == null ? List.of() : superCall.arguments();
            Constructor target = superCall == null ? checker.fittingConstructors(superclass, arguments).getFirst() : (Constructor) checker.target(superCall);
            List<String> statements = new ArrayList<>();
            String passed = constructorArguments(superclass, target, arguments, statements);
            statements.forEach(out::line);
            out.line("super(" + passed + ");");
        }
        if (constructor != null) {
            if (superCall != null) statements(((BlockStatement) constructor.body()).statements().stream().skip(1).toList());
            else writeBody(out, constructor.body());
        }
        out.close();
        scope = outer;
    }

    // ---- statements. Each returns whether what's after it can be reached, by the rules Java has for that

    @Override
    void writeBody(JavaWriter target, Statement body) {
        JavaWriter outer = out;
        boolean outerBreak = hasBreak;
        out = target;
        nesting++;
        if (body(body)) {
            if (scope.javaReturnType().equals("Object") && scope.returnType() == Basic.NONE) out.line("return null;");
            else if (!scope.javaReturnType().equals("void")) out.line("return " + placeholder(scope.returnType()).text() + ";");
        }
        nesting--;
        hasBreak = outerBreak;
        out = outer;
    }

    /** What's between the { and } of something */
    private boolean body(Statement statement) {
        nesting++;
        boolean completes = statement instanceof BlockStatement block ? statements(block.statements()) : statement == null || statement(statement);
        nesting--;
        return completes;
    }

    private boolean statements(List<Statement> statements) {
        for (Statement statement : statements) {
            if (statement != null && !statement(statement)) return false; // Java doesn't allow code that can't be reached
        }
        return true;
    }

    private boolean statement(Statement statement) {
        out.at(line(statement));
        switch (statement) {
            case ExpressionStatement stmt -> discard(stmt.expression());
            case PrintStatement stmt -> out.line("System.out.println(" + text(stmt.expression()).bare() + ");");
            case VarStatement stmt -> out.line(define(stmt.name(), stmt.initializer() == null ? initial(checker.local(stmt.name()).type) : value(stmt.initializer(), checker.local(stmt.name()).type)));
            case FunctionStatement stmt -> localFunction(stmt);
            case BlockStatement stmt -> {
                out.open("");
                boolean completes = body(stmt);
                out.close();
                return completes;
            }
            case IfStatement stmt -> { return ifStatement(stmt); }
            case WhileStatement stmt -> { return whileStatement(stmt); }
            case ForStatement stmt -> forStatement(stmt);
            case MatchStatement stmt -> { return matchStatement(stmt); }
            case OnStatement stmt -> on(stmt);
            case DispatchStatement stmt -> dispatch(stmt);
            case BreakStatement stmt -> {
                hasBreak = true;
                out.line("break;");
                return false;
            }
            case ContinueStatement stmt -> {
                out.line("continue;");
                return false;
            }
            case ReturnStatement stmt -> {
                if (stmt.value() != null && scope.returnType() != Basic.NONE) {
                    out.line("return " + value(stmt.value(), scope.returnType()).bare() + ";");
                } else {
                    if (stmt.value() != null) discard(stmt.value());
                    out.line(scope.javaReturnType().equals("Object") ? "return null;" : "return;");
                }
                return false;
            }
            default -> {} // imports and pass
        }
        return true;
    }

    /** An expression whose value isn't used */
    private void discard(Expression expression) {
        switch (expression) {
            case GroupingExpression group -> discard(group.expression());
            case SafeExpression safe -> {
                out.open("if (" + safeTest(safe) + ")");
                discard(safe.access());
                out.close();
            }
            case TernaryExpression ternary -> {
                out.open("if (" + condition(ternary.condition()).bare() + ")");
                discard(ternary.thenBranch());
                out.next("else");
                discard(ternary.elseBranch());
                out.close();
            }
            default -> {
                List<String> outer = before;
                before = new ArrayList<>();
                Code code = raw(expression, true);
                boolean isAssignment = expression instanceof AssignExpression || expression instanceof SetExpression || expression instanceof CompoundAssignExpression || expression instanceof IndexSetExpression;
                boolean isCall = (expression instanceof CallExpression || expression instanceof NewExpression) && code.bare().equals(code.text()); // and not a cast
                writeWith(before, isAssignment || isCall ? code.bare() + ";" : "ScriptRuntime.ignore(" + code.bare() + ");");
                before = outer;
            }
        }
    }

    // In a block, as the variables these define are only for this statement
    private void writeWith(List<String> statements, String statement) {
        if (!statements.isEmpty()) out.open("");
        statements.forEach(out::line);
        out.line(statement);
        if (!statements.isEmpty()) out.close();
    }

    private void localFunction(FunctionStatement stmt) {
        Local local = checker.local(stmt.name());
        Type.Function type = (Type.Function) local.type;
        if (!local.isShared()) {
            out.line(define(stmt.name(), storedFunction(stmt.name().lexeme(), type, stmt.parameters(), stmt.body())));
        } else { // it calls itself
            out.line(define(stmt.name(), code("null", "ScriptFunction", type)));
            out.line(names.of(stmt.name().lexeme()) + "[0] = " + storedFunction(stmt.name().lexeme(), type, stmt.parameters(), stmt.body()).text() + ";");
        }
    }

    private static Token alias(IfStatement stmt) {
        return stmt.condition() instanceof TypeBinaryExpression test ? test.alias() : stmt.condition() instanceof PresentExpression test ? test.alias() : null;
    }

    private boolean ifStatement(IfStatement stmt) {
        if (alias(stmt) != null) return ifWithAlias(stmt);
        out.open("if (" + condition(stmt.condition()).bare() + ")");
        boolean completes = body(stmt.thenBranch());
        Statement rest = stmt.elseBranch();
        while (rest instanceof IfStatement next && alias(next) == null) {
            out.at(line(next));
            out.next("else if (" + condition(next.condition()).bare() + ")");
            completes |= body(next.thenBranch());
            rest = next.elseBranch();
        }
        return elseBranch(rest, completes);
    }

    private boolean elseBranch(Statement branch, boolean completes) {
        if (branch != null) {
            out.next("else");
            completes |= body(branch);
        }
        out.close();
        return completes || branch == null;
    }

    // if value is Type -> alias: and if value ? alias:
    private boolean ifWithAlias(IfStatement stmt) {
        Token alias = alias(stmt);
        TypeBinaryExpression test = stmt.condition() instanceof TypeBinaryExpression is ? is : null;
        Code value = value(test != null ? test.left() : ((PresentExpression) stmt.condition()).value());
        value = value.cast(Code.boxed(value.javaType()));
        String name = temporary("value");
        String condition = value.text() + " instanceof " + value.javaType() + " " + name;
        Code found = code(name, value.javaType(), value.type());
        boolean isBlock = false;
        if (test != null) {
            Type type = (Type) checker.target(test);
            String instance = isInstance(value.text(), type);
            isBlock = !instance.matches("(?s).* instanceof [\\w.$]+");
            condition = isBlock ? isInstance(name, type) : instance + " " + name;
            found = code(name, isBlock ? value.javaType() : instance.substring(instance.lastIndexOf(' ') + 1), Type.present(type) == Basic.DECIMAL ? Basic.UNKNOWN : isBlock ? value.type() : type);
        }
        if (isBlock) {
            out.open("");
            out.line(value.javaType() + " " + name + " = " + value.bare() + ";");
        }
        out.open("if (" + condition + ")");
        out.line(define(alias, found));
        boolean completes = elseBranch(stmt.elseBranch(), body(stmt.thenBranch()));
        if (isBlock) out.close();
        return completes;
    }

    // Java looks at the value of these, and doesn't allow code it thinks is never reached
    private boolean isConstant(Expression expression) {
        return switch (expression) {
            case LiteralExpression literal -> true;
            case GroupingExpression group -> isConstant(group.expression());
            case UnaryExpression unary -> isConstant(unary.right());
            case BinaryExpression binary -> isConstant(binary.left()) && isConstant(binary.right());
            case LogicalExpression logical -> isConstant(logical.left()) && isConstant(logical.right());
            case TernaryExpression ternary -> isConstant(ternary.condition()) && isConstant(ternary.thenBranch()) && isConstant(ternary.elseBranch());
            case PresentExpression present -> true;
            case VariableExpression variable -> checker.target(variable) instanceof Definition;
            case GetExpression get -> checker.target(get) instanceof Definition || checker.type(get.object()) instanceof Type.Reference;
            default -> false;
        };
    }

    private boolean whileStatement(WhileStatement stmt) {
        boolean isEndless = stmt.condition() instanceof LiteralExpression literal && Boolean.TRUE.equals(literal.value());
        String condition = condition(stmt.condition()).bare();
        out.open("while (" + (isConstant(stmt.condition()) && !isEndless ? "ScriptRuntime.isTrue(" + condition + ")" : condition) + ")");
        boolean outerBreak = hasBreak;
        hasBreak = false;
        body(stmt.body());
        boolean completes = !isEndless || hasBreak;
        hasBreak = outerBreak;
        out.close();
        return completes;
    }

    private void forStatement(ForStatement stmt) {
        Type type = checker.type(stmt.range());
        Local local = stmt.name() == null ? null : checker.local(stmt.name());
        List<String> definitions = new ArrayList<>();
        List<String> statements = new ArrayList<>();
        String header;
        if (type == Basic.RANGE) {
            boolean isSame = local != null && local.type == Basic.INTEGER && local.isPlain(); // otherwise each round needs its own
            String name = isSame ? names.of(stmt.name().lexeme()) : temporary("i");
            if (isSame) name(stmt.name(), name);
            else if (local != null) definitions.add(define(stmt.name(), code(name, "long", Basic.INTEGER)));
            Code start;
            Code end;
            if (stmt.range() instanceof RangeExpression range) {
                start = start(range);
                end = end(range);
            } else {
                Code range = bind(value(stmt.range()), statements);
                start = code(range.text() + ".start()", "long", Basic.INTEGER);
                end = code(range.text() + ".end()", "long", Basic.INTEGER);
            }
            String last = end.text().matches("\\d+L") ? end.text() : temporary("end");
            header = "for (long " + name + " = " + start.bare() + (last.equals(end.text()) ? "" : ", " + last + " = " + end.bare()) + "; " + name + " <= " + last + "; " + name + "++)";
        } else if (type instanceof Type.Collection collection) {
            boolean isMap = collection.kind().equals("map");
            String element = temporary(isMap ? "entry" : "element");
            header = "for (var " + element + " : " + value(stmt.range()).text() + ".values()" + (isMap ? ".entrySet()" : "") + ")";
            if (local != null) definitions.add(define(stmt.name(), code(element + (isMap ? ".getKey()" : ""), "Object", collection.elements().getFirst())));
            if (stmt.valueName() != null) definitions.add(define(stmt.valueName(), code(element + ".getValue()", "Object", collection.elements().getLast())));
        } else {
            throw unknownType(stmt.keyword());
        }
        if (!statements.isEmpty()) out.open("");
        statements.forEach(out::line);
        out.open(header);
        definitions.forEach(out::line);
        boolean outerBreak = hasBreak;
        body(stmt.body());
        hasBreak = outerBreak;
        out.close();
        if (!statements.isEmpty()) out.close();
    }

    private boolean matchStatement(MatchStatement stmt) {
        List<String> statements = new ArrayList<>();
        Code value = bind(value(stmt.condition()), statements);
        boolean isBlock = !statements.isEmpty() || stmt.cases().isEmpty();
        if (isBlock) out.open("");
        statements.forEach(out::line);
        boolean completes = false;
        for (int i = 0; i < stmt.cases().size(); i++) {
            MatchStatement.Case matchCase = stmt.cases().get(i);
            if (matchCase.patterns().getFirst() != null) out.at(line(matchCase.patterns().getFirst()));
            String header = "if (" + matches(value, matchCase.patterns()) + ")";
            if (i == 0) out.open(header);
            else out.next("else " + header);
            completes |= body(matchCase.branch());
        }
        if (stmt.cases().isEmpty()) {
            completes = body(stmt.defaultBranch());
        } else {
            out.next("else");
            // only an enum can be matched without a default, and it can be none
            if (stmt.defaultBranch() == null) out.line("throw ScriptRuntime.noMatch(" + value.text() + ");");
            else completes |= body(stmt.defaultBranch());
            out.close();
        }
        if (isBlock) out.close();
        return completes;
    }

    // ---- events

    private static List<VarStatement> eventFields(Definition event) {
        return ((EventStatement) event.statement).fields();
    }

    private NativeClass nativeEvent(Definition event) {
        if (!((EventStatement) event.statement).isNative()) return null;
        return checker.nativeClass(((Type.Named) checker.variableType(eventFields(event).getFirst(), event.script, null)).definition());
    }

    private void on(OnStatement stmt) {
        Definition event = (Definition) checker.target(stmt);
        if (event == null) { // InitializedEvent
            if (nesting > 0) throw unsupported(stmt.eventName(), "'on InitializedEvent' inside of other code");
            initializers.add(stmt);
            return;
        }
        NativeClass nativeClass = nativeEvent(event);
        String java = nativeClass == null ? names.of(event, script) : Names.of(nativeClass);
        String type = nativeClass != null && java.equals("Object") ? "ScriptRuntime.nativeClass(" + quote(nativeClass.scriptName()) + ").javaClass()" : java + ".class";
        String name = temporary("event");
        Scope outer = scope;
        scope = new Scope(outer.self(), outer.selfClass(), Basic.NONE, "void");
        out.open("ScriptRuntime.subscribe(" + names.classOf(script) + ".events$, " + type + ", " + name + " ->");
        for (OnStatement.ListenerParameter parameter : stmt.parameters()) {
            VarStatement field = eventFields(event).stream().filter(other -> other.name().lexeme().equals(parameter.name().lexeme())).findFirst().orElseThrow();
            Type fieldType = checker.variableType(field, event.script, null);
            out.line(define(parameter.name(), code(nativeClass != null ? name : name + "." + names.of(field.name().lexeme()) + "()", javaType(fieldType), fieldType)));
            if (parameter.filter() != null) out.line("if (!" + condition(parameter.filter()).text() + ") return;");
        }
        writeBody(out, stmt.body());
        out.close(");");
        scope = outer;
    }

    private void dispatch(DispatchStatement stmt) {
        Definition event = (Definition) checker.target(stmt);
        List<String> statements = new ArrayList<>();
        String arguments = fieldArguments(eventFields(event), event.script, null, stmt.arguments(), statements);
        String value = nativeEvent(event) != null ? arguments : "new " + names.of(event, script) + "(" + arguments + ")";
        writeWith(statements, "ScriptRuntime.dispatch(" + names.classOf(script) + ".events$, " + value + ");");
    }

    // ---- lines, with 0 if it isn't known

    private static int line(Statement statement) {
        return switch (statement) {
            case VisibleElement element -> element.name().line();
            case ExpressionStatement stmt -> line(stmt.expression());
            case PrintStatement stmt -> stmt.keyword().line();
            case IfStatement stmt -> stmt.keyword().line();
            case WhileStatement stmt -> stmt.keyword().line();
            case ForStatement stmt -> stmt.keyword().line();
            case MatchStatement stmt -> stmt.keyword().line();
            case BreakStatement stmt -> stmt.keyword().line();
            case ContinueStatement stmt -> stmt.keyword().line();
            case ReturnStatement stmt -> stmt.keyword().line();
            case OnStatement stmt -> stmt.eventName().line();
            case DispatchStatement stmt -> stmt.eventName().line();
            default -> 0;
        };
    }

    // The line an expression starts on, or of the first part of it that knows
    private static int line(Expression expression) {
        return switch (expression) {
            case VariableExpression variable -> variable.name().line();
            case AssignExpression assignment -> assignment.name().line();
            case ThisExpression self -> self.keyword().line();
            case SuperExpression parent -> parent.keyword().line();
            case NewExpression creation -> creation.keyword().line();
            case MatchExpression match -> match.keyword().line();
            case CollectionLiteralExpression collection -> collection.keyword().line();
            case GroupingExpression group -> line(group.expression());
            case UnaryExpression unary -> unary.operator().line();
            case CompoundAssignExpression assignment -> first(assignment.target(), assignment.operator());
            case CallExpression call -> first(call.callee(), call.paren());
            case GetExpression get -> first(get.object(), get.name());
            case SetExpression set -> first(set.object(), set.name());
            case IndexExpression index -> first(index.object(), index.bracket());
            case IndexSetExpression index -> first(index.object(), index.bracket());
            case SafeExpression safe -> first(safe.object(), safe.value());
            case BinaryExpression binary -> first(binary.left(), binary.operator());
            case LogicalExpression logical -> first(logical.left(), logical.operator());
            case TernaryExpression ternary -> first(ternary.condition(), ternary.operator());
            default -> 0;
        };
    }

    private static int first(Expression start, Token token) {
        int line = line(start);
        return line != 0 ? line : token.line();
    }
}
