package com.terminalvelocitycabbage.tvscript.analysis;

import com.terminalvelocitycabbage.tvscript.analysis.Definitions.Definition;
import com.terminalvelocitycabbage.tvscript.analysis.Definitions.Script;
import com.terminalvelocitycabbage.tvscript.analysis.Type.Basic;
import com.terminalvelocitycabbage.tvscript.analysis.Type.Collection;
import com.terminalvelocitycabbage.tvscript.analysis.Type.Function;
import com.terminalvelocitycabbage.tvscript.analysis.Type.Generic;
import com.terminalvelocitycabbage.tvscript.analysis.Type.Named;
import com.terminalvelocitycabbage.tvscript.analysis.Type.Optional;
import com.terminalvelocitycabbage.tvscript.analysis.Type.Parameter;
import com.terminalvelocitycabbage.tvscript.analysis.Type.Reference;
import com.terminalvelocitycabbage.tvscript.ast.Expression;
import com.terminalvelocitycabbage.tvscript.ast.Expression.*;
import com.terminalvelocitycabbage.tvscript.ast.Statement;
import com.terminalvelocitycabbage.tvscript.ast.Statement.*;
import com.terminalvelocitycabbage.tvscript.ast.Statement.OnStatement.ListenerParameter;
import com.terminalvelocitycabbage.tvscript.ast.VisibleElement;
import com.terminalvelocitycabbage.tvscript.errors.CompileError;
import com.terminalvelocitycabbage.tvscript.errors.DefaultDiagnosticReporter;
import com.terminalvelocitycabbage.tvscript.errors.DiagnosticReporter;
import com.terminalvelocitycabbage.tvscript.execution.NativeClass;
import com.terminalvelocitycabbage.tvscript.execution.TVScriptNativeFunction;
import com.terminalvelocitycabbage.tvscript.execution.TVType;
import com.terminalvelocitycabbage.tvscript.parsing.Token;
import com.terminalvelocitycabbage.tvscript.parsing.TokenType;
import com.terminalvelocitycabbage.tvscript.util.AstUtils;

import java.util.*;
import java.util.function.Supplier;

import static com.terminalvelocitycabbage.tvscript.analysis.Type.Basic.*;

/**
 * Finds mistakes in scripts before they run. Visiting an expression returns the type of its value, visiting a statement whether the
 * one after it can be reached.
 */
public class TypeChecker implements Statement.Visitor<Boolean>, Expression.Visitor<Type> {

    /** A variable or parameter inside of a function, or anything else that isn't seen by the whole script */
    public static final class Local {
        public final Type type;
        final boolean isConst;
        private final Context context;
        private boolean isCaptured;
        private boolean isAssigned;

        Local(Type type, boolean isConst, Context context) {
            this.type = type;
            this.isConst = isConst;
            this.context = context;
        }

        /** Whether functions inside of the one that defines it have to see it change, which Java doesn't let lambdas do */
        public boolean isShared() {
            return isCaptured && isAssigned;
        }

        /** Whether nothing depends on it being a variable of its own in each round of a loop */
        public boolean isPlain() {
            return !isCaptured && !isAssigned;
        }
    }

    /** What an argument is for: the index of the parameter, and its type for this call in particular */
    public record Passed(int index, Type type) {}

    /** The overload a use of an operator calls */
    public record Operator(Definition owner, FunctionStatement function, Type result) {}

    /** In the assigned variables of a context while one that's optional is known to not be none */
    private record Present(boolean isConst) {}

    /** Where the code being checked is, and what's known at that point of it */
    private static final class Context {
        final Script script;
        final Definition owner; // the class, type or trait it's a member of, or null
        List<GenericParameter> generics;
        Type thisType; // null without an object
        final List<Map<String, Local>> scopes = new ArrayList<>(); // innermost last
        Set<Object> assigned = identitySet(); // locals that have a value, and const fields set so far by a constructor
        boolean isLoading; // runs from top to bottom while the script loads, so only sees variables above it
        Type returnType;
        List<VarStatement> constFields; // what a constructor has to set, or null elsewhere
        CallExpression superCall; // the only place a constructor can call super(...)
        int loopDepth;
        boolean hasBreak;

        Context(Script script, Definition owner, List<GenericParameter> generics, Type thisType) {
            this.script = script;
            this.owner = owner;
            this.generics = generics;
            this.thisType = thisType;
        }

        /** For a function defined here, which can use what's around it */
        Context(Context outer, List<GenericParameter> generics) {
            this(outer.script, outer.owner, concat(outer.generics, generics), outer.thisType);
            scopes.addAll(outer.scopes);
            assigned.addAll(outer.assigned);
            assigned.removeIf(known -> known instanceof Present present && !present.isConst()); // can be none again once the function runs
        }
    }

    /** A field or method. Only one of field and method is set, and neither for a native one */
    public record Member(Definition owner, Token visibility, Type type, VarStatement field, FunctionStatement method) {
        public boolean isMethod() {
            return method != null || field == null && type instanceof Function;
        }

        public boolean isAbstract() {
            return method != null && method.body() == null;
        }
    }

    private static final Script NATIVE_SCRIPT = new Script("", "", List.of());

    private final DiagnosticReporter reporter;
    private final Set<String> reported = new HashSet<>();
    private final Definitions definitions = new Definitions(this::report);
    private final Map<String, TVScriptNativeFunction> nativeFunctions = new HashMap<>();
    private final Map<String, NativeClass> nativeClasses = new HashMap<>();
    private final Map<String, Definition> nativeDefinitions = new HashMap<>();
    private final Map<Definition, List<Named>> parents = new HashMap<>();
    private final Set<Definition> resolvingParents = new HashSet<>();
    private final Map<VarStatement, Type> variableTypes = new IdentityHashMap<>();
    private final Map<GenericParameter, Generic> genericTypes = new IdentityHashMap<>();
    private final Set<Object> loadedVariables = identitySet(); // top-level ones above the statement being checked
    private final Map<Object, Present> present = new IdentityHashMap<>(); // by local or top-level variable
    private Set<Object> cleared = identitySet(); // Presents of variables that the loop being checked sets to what can be none
    private final Set<LogicalExpression> optionalOperators = identitySet();
    private Set<Object> reads = identitySet(); // variables, for finding loops that never end
    private Set<Object> writes = identitySet();
    private Context context;

    // What was found out about each part of the code, which is what the compiler works with
    private final Map<Expression, Type> types = new IdentityHashMap<>();
    private final Map<Object, Object> targets = new IdentityHashMap<>();
    private final Map<Token, Local> locals = new IdentityHashMap<>();
    private final Map<Argument, Passed> passed = new IdentityHashMap<>();

    public TypeChecker() {
        this(new DefaultDiagnosticReporter());
    }

    public TypeChecker(DiagnosticReporter reporter) {
        this(List.of(), List.of(), reporter);
    }

    public TypeChecker(java.util.Collection<TVScriptNativeFunction> nativeFunctions, java.util.Collection<NativeClass> nativeClasses, DiagnosticReporter reporter) {
        this.reporter = reporter;
        for (TVScriptNativeFunction function : nativeFunctions) this.nativeFunctions.put(function.name(), function);
        Token isPublic = new Token(TokenType.PUBLIC, "public", null, 0);
        for (NativeClass nativeClass : nativeClasses) {
            String name = nativeClass.scriptName();
            this.nativeClasses.put(name, nativeClass);
            nativeDefinitions.put(name, new Definition(NATIVE_SCRIPT, new ClassStatement(new Token(TokenType.IDENTIFIER, name, null, 0),
                    List.of(), null, List.of(), List.of(), List.of(), List.of(), List.of(), true, isPublic)));
        }
    }

    public void check(List<Statement> statements) {
        check(statements, "default", "default");
    }

    /** Makes the definitions of a script known. Scripts that use each other all have to be registered before the first is checked */
    public void registerDefinitions(List<Statement> statements, String scriptPath, String module) {
        definitions.add(scriptPath, module, statements);
    }

    public void check(List<Statement> statements, String scriptPath, String module) {
        Script script = definitions.add(scriptPath, module, statements);
        definitions.resolveImports(script);
        context = new Context(script, null, List.of(), null);
        context.isLoading = true;
        for (Statement statement : statements) {
            if (statement != null) check(statement);
        }
    }

    /** The scripts that were checked, in that order */
    public java.util.Collection<Script> scripts() {
        return definitions.scripts.values();
    }

    /** The type of a value, with what's known about it at that point of the code */
    public Type type(Expression expression) {
        return types.getOrDefault(expression, UNKNOWN);
    }

    /**
     * What an expression or statement refers to: a Local, Definition or Member for a name, a Constructor for new and super(...), an
     * Operator, the Definition of an event, the Type of an 'is' or 'as', and for target += value the assignment it stands for
     */
    public Object target(Object node) {
        return targets.get(node);
    }

    /** The variable that's defined with a name */
    public Local local(Token name) {
        return locals.get(name);
    }

    public Passed passed(Argument argument) {
        return passed.get(argument);
    }

    public TVScriptNativeFunction nativeFunction(String name) {
        return nativeFunctions.get(name);
    }

    /** Every checked 'and' and 'or' that looks at whether its left side is none, instead of whether it's true */
    public Set<LogicalExpression> optionalOperators() {
        return optionalOperators;
    }

    /** Every checked expression that has to be a decimal even if its value is an integer, because of what it's passed to or its other branch */
    public Set<Expression> decimals() {
        Set<Expression> decimals = identitySet();
        types.forEach((expression, type) -> {
            boolean hasBranches = expression instanceof TernaryExpression || expression instanceof MatchExpression || expression instanceof LogicalExpression;
            if (hasBranches && Type.present(type) == DECIMAL) decimals.add(expression);
        });
        passed.forEach((argument, passed) -> {
            if (Type.present(passed.type()) == DECIMAL) decimals.add(argument.value());
        });
        return decimals;
    }

    // ---- helpers

    private void error(Token token, String message) {
        report(new CompileError(token, message));
    }

    // some definitions are looked at several times, such as ones whose type is inferred
    private void report(CompileError error) {
        reporter.startScript(context.script.path); // which can be another one than the script being checked, if that uses it
        if (reported.add(context.script.path + error.token.line() + error.getMessage())) reporter.compileError(error);
    }

    private static <T> Set<T> identitySet() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }

    private static <T> List<T> concat(List<T> first, List<T> second) {
        List<T> all = new ArrayList<>(first);
        all.addAll(second);
        return all;
    }

    private <T> T in(Context inner, Supplier<T> check) {
        Context outer = context;
        context = inner;
        try {
            return check.get();
        } finally {
            context = outer;
        }
    }

    private boolean check(Statement statement) {
        return statement.accept(this);
    }

    private boolean checkAll(List<Statement> statements) {
        boolean completes = true;
        for (Statement statement : statements) {
            if (statement != null) completes &= check(statement);
        }
        return completes;
    }

    private boolean checkScoped(Supplier<Boolean> check) {
        context.scopes.add(new HashMap<>());
        boolean completes = check.get();
        context.scopes.removeLast();
        return completes;
    }

    private Type check(Expression expression) {
        Type type = expression.accept(this);
        types.put(expression, type);
        return type;
    }

    /** Checks a value that's stored or passed somewhere with a known type */
    private Type check(Expression value, Type expected, Token token) {
        Type type = value instanceof CollectionLiteralExpression literal ? checkLiteral(literal, expected) : check(value);
        checkFits(type, expected, token);
        return type;
    }

    private void checkFits(Type type, Type expected, Token token) {
        if (fits(type, expected)) return;
        if (type == NONE) {
            error(token, "Expected " + expected + " but got none. If it can be missing, its type has to be '" + expected + "?'.");
        } else {
            error(token, "Expected " + expected + " but got " + type + "."
                    + (type instanceof Optional optional && fits(optional.type(), expected) ? " Use 'or' to give a default for none, or 'if ... ? name:' to name the value if there is one." : ""));
        }
    }

    private void checkCondition(Expression condition, Token token) {
        Type type = check(condition);
        if (!fits(type, BOOLEAN)) {
            error(token, "Condition must be a boolean, but is " + type + "." + (type instanceof Optional ? " Put a '?' after the value to check that it isn't none." : ""));
        }
    }

    // ---- optionals

    private void checkCanBeNone(Type type, Token token) {
        if (type instanceof Optional || type instanceof Generic || canBeNone(type)) return;
        error(token, "This doesn't need a '?', because a value of type " + type + " can't be none here.");
    }

    // The local or top-level variable an expression is, or null
    private Object variable(Expression expression) {
        if (!(expression instanceof VariableExpression variable)) return null;
        Local local = findLocal(variable.name().lexeme());
        if (local != null) return local;
        Definition definition = find(context.script, variable.name().lexeme());
        return definition != null && definition.statement instanceof VarStatement statement ? statement : null;
    }

    /** The type of a value regardless of whether it's known to be none right now, so that checking it twice isn't an error */
    private Type checkOptional(Expression value) {
        Type type = check(value);
        Object variable = variable(value);
        return variable == null ? type : variable instanceof Local local ? local.type : variableTypes.getOrDefault((VarStatement) variable, type);
    }

    private Present present(Object variable) {
        return present.computeIfAbsent(variable, key -> new Present(variable instanceof Local local ? local.isConst : ((VarStatement) variable).isConst()));
    }

    private void setPresent(Expression value) {
        Object variable = variable(value);
        if (variable != null) context.assigned.add(present(variable));
    }

    /** Remembers which variables aren't none when a condition turned out to be true or false */
    private void assume(Expression condition, boolean result) {
        switch (condition) {
            case GroupingExpression group -> assume(group.expression(), result);
            case UnaryExpression not when not.operator().type() == TokenType.BANG -> assume(not.right(), !result);
            case PresentExpression test when result -> setPresent(test.value());
            case BinaryExpression test when test.operator().type() == (result ? TokenType.BANG_EQUAL : TokenType.EQUAL_EQUAL) -> {
                if (isNone(test.right())) setPresent(test.left());
                else if (isNone(test.left())) setPresent(test.right());
            }
            case LogicalExpression both when both.operator().type() == (result ? TokenType.AND : TokenType.OR) -> {
                assume(both.left(), result);
                assume(both.right(), result);
            }
            default -> {}
        }
    }

    private static boolean isNone(Expression expression) {
        return expression instanceof LiteralExpression literal && literal.value() == null;
    }

    // ---- definitions

    private Definition find(Script script, String name) {
        Definition definition = definitions.find(script, name);
        return definition != null ? definition : nativeDefinitions.get(name);
    }

    public static boolean isTrait(Definition definition) {
        return definition.statement instanceof TraitStatement;
    }

    private static boolean isObjectType(Definition definition) {
        return definition.statement instanceof ClassStatement || definition.statement instanceof TypeStatement || isEnum(definition) || isTrait(definition);
    }

    private static boolean isEnum(Definition definition) {
        return definition.statement instanceof EnumStatement;
    }

    public static List<GenericParameter> generics(Definition definition) {
        return switch (definition.statement) {
            case ClassStatement stmt -> stmt.genericParameters();
            case TraitStatement stmt -> stmt.genericParameters();
            case TypeStatement stmt -> stmt.genericParameters();
            default -> List.of();
        };
    }

    public static List<VarStatement> fields(Definition definition) {
        return switch (definition.statement) {
            case ClassStatement stmt -> stmt.fields();
            case TraitStatement stmt -> stmt.fields();
            case TypeStatement stmt -> stmt.fields();
            case EnumStatement stmt -> stmt.fields();
            default -> List.of();
        };
    }

    public static List<FunctionStatement> methods(Definition definition, boolean isShared) {
        return switch (definition.statement) {
            case ClassStatement stmt -> isShared ? stmt.staticMethods() : stmt.methods();
            case TraitStatement stmt -> isShared ? List.of() : stmt.methods();
            case TypeStatement stmt -> isShared ? List.of() : stmt.methods();
            default -> List.of();
        };
    }

    /** The Java class behind a native class, or null */
    public NativeClass nativeClass(Definition definition) {
        return definition.statement instanceof ClassStatement stmt && stmt.isNative() ? nativeClasses.get(definition.name()) : null;
    }

    // The superclass first, then traits
    public List<Named> parents(Definition definition) {
        List<Named> known = parents.get(definition);
        if (known != null) return known;
        resolvingParents.add(definition);
        List<Named> result = new ArrayList<>();
        if (definition.statement instanceof ClassStatement stmt && stmt.superclass() != null) addParent(definition, stmt.superclass(), false, result);
        List<Token> traits = switch (definition.statement) {
            case ClassStatement stmt -> stmt.traits();
            case TraitStatement stmt -> stmt.traits();
            case TypeStatement stmt -> stmt.traits();
            default -> List.of();
        };
        for (Token trait : traits) addParent(definition, trait, true, result);
        resolvingParents.remove(definition);
        parents.put(definition, result);
        return result;
    }

    private void addParent(Definition child, Token name, boolean isTrait, List<Named> result) {
        Definition parent = find(child.script, name.lexeme());
        if (parent == null) {
            error(name, "Unknown " + (isTrait ? "trait" : "class") + " '" + name.lexeme() + "'.");
        } else if (isTrait && !isTrait(parent)) {
            error(name, "Only traits can be implemented.");
        } else if (!isTrait && !(parent.statement instanceof ClassStatement)) {
            error(name, "Superclass must be a class.");
        } else if (resolvingParents.contains(parent)) {
            error(name, "'" + child.name() + "' can't inherit from itself.");
        } else {
            if (name.lexeme().contains(".")) definitions.checkAccess(child.script, name, parent);
            parents(parent);
            result.add(new Named(parent, List.of()));
        }
    }

    public Definition superclass(Definition definition) {
        return parents(definition).stream().map(Named::definition).filter(parent -> !isTrait(parent)).findFirst().orElse(null);
    }

    private static boolean isSame(Definition a, Definition b) {
        return a == b || a.statement instanceof ClassStatement first && first.isNative()
                && b.statement instanceof ClassStatement second && second.isNative() && a.name().equals(b.name());
    }

    public boolean isSubtype(Definition child, Definition parent) {
        return isSame(child, parent) || parents(child).stream().anyMatch(type -> isSubtype(type.definition(), parent));
    }

    // ---- types

    private Type resolveType(Token token) {
        return resolveType(token.lexeme(), token, context.script, context.generics);
    }

    private Type resolveType(Token token, Definition owner, List<GenericParameter> generics) {
        return resolveType(token.lexeme(), token, owner.script, concat(generics(owner), generics));
    }

    private Type returnType(Token token, Script script, List<GenericParameter> generics) {
        return token == null ? NONE : resolveType(token.lexeme(), token, script, generics);
    }

    private Type resolveType(String type, Token token, Script script, List<GenericParameter> generics) {
        if (script != context.script) return in(new Context(script, null, generics, null), () -> resolveType(type, token, script, generics));
        String name = type.trim();
        if (name.startsWith("(")) {
            int end = AstUtils.parametersEnd(name);
            List<Parameter> parameters = new ArrayList<>();
            for (String parameter : AstUtils.splitTopLevel(name.substring(1, end), ',')) {
                int space = parameter.lastIndexOf(' ');
                parameters.add(new Parameter(parameter.substring(space + 1), resolveType(parameter.substring(0, space), token, script, generics), false));
            }
            return new Function(parameters, resolveType(name.substring(end + 5), token, script, generics), List.of(), null);
        }
        if (name.endsWith("?")) return optional(resolveType(name.substring(0, name.length() - 1), token, script, generics));

        int bracket = name.indexOf('[') == -1 ? name.indexOf('<') : name.indexOf('<') == -1 ? name.indexOf('[') : Math.min(name.indexOf('['), name.indexOf('<'));
        String base = bracket == -1 ? name : name.substring(0, bracket);
        List<Type> arguments = new ArrayList<>();
        if (bracket != -1) {
            for (String argument : AstUtils.splitTopLevel(name.substring(bracket + 1, name.length() - 1), base.equals("map") ? '|' : ',')) {
                arguments.add(resolveType(argument, token, script, generics));
            }
        }

        switch (base) {
            case "integer", "decimal", "boolean", "string", "range", "none", "object": return Basic.valueOf(base.toUpperCase());
            case "list", "set": return new Collection(base, arguments.isEmpty() ? List.of(UNKNOWN) : arguments);
            case "map": return new Collection(base, arguments.size() < 2 ? List.of(UNKNOWN, UNKNOWN) : arguments);
        }
        for (GenericParameter generic : generics) {
            if (generic.name().lexeme().equals(base)) return generic(generic, script);
        }
        Definition definition = find(script, base);
        if (definition == null) {
            error(token, "Unknown type '" + base + "'.");
            return UNKNOWN;
        }
        if (!isObjectType(definition)) {
            error(token, "'" + base + "' isn't a type.");
            return UNKNOWN;
        }
        if (base.contains(".")) definitions.checkAccess(script, token, definition);
        if (!arguments.isEmpty()) checkTypeArguments(token, base, definition.script, generics(definition), arguments);
        return new Named(definition, arguments.size() == generics(definition).size() ? arguments : List.of());
    }

    private static Type optional(Type type) {
        return type instanceof Optional || type == UNKNOWN ? type : new Optional(type);
    }

    private Generic generic(GenericParameter parameter, Script script) {
        Generic known = genericTypes.get(parameter);
        if (known == null) {
            known = new Generic(parameter, bounds(script, parameter.superclassConstraint(), parameter.traitConstraints(), new HashSet<>()));
            genericTypes.put(parameter, known);
        }
        return known;
    }

    // What a constraint requires: at most one class, and traits
    private List<Type> bounds(Script script, Token base, List<Token> traits, Set<Definition> visited) {
        if (script != context.script) return in(new Context(script, null, List.of(), null), () -> bounds(script, base, traits, visited));
        List<Type> bounds = new ArrayList<>();
        if (base != null) {
            Definition definition = find(script, base.lexeme());
            if (definition != null && definition.statement instanceof ConstraintStatement constraint) {
                if (!visited.add(definition)) error(base, "Constraint '" + definition.name() + "' refers to itself.");
                else bounds.addAll(bounds(definition.script, constraint.superclassConstraint(), constraint.traitConstraints(), visited));
            } else if (definition != null && isObjectType(definition)) {
                bounds.add(new Named(definition, List.of()));
            } else {
                error(base, "Unknown class or constraint '" + base.lexeme() + "'.");
            }
        }
        for (Token trait : traits) {
            Definition definition = find(script, trait.lexeme());
            if (definition != null && isTrait(definition)) bounds.add(new Named(definition, List.of()));
            else error(trait, "Unknown trait '" + trait.lexeme() + "' in constraint.");
        }
        return bounds;
    }

    private void checkTypeArguments(Token token, String name, Script script, List<GenericParameter> parameters, List<Type> arguments) {
        if (parameters.size() != arguments.size()) {
            error(token, "Type argument count mismatch for '" + name + "': expected " + parameters.size() + ", got " + arguments.size() + ".");
            return;
        }
        for (int i = 0; i < parameters.size(); i++) checkBounds(token, generic(parameters.get(i), script), arguments.get(i));
    }

    private void checkBounds(Token token, Generic generic, Type argument) {
        for (Type bound : generic.bounds()) {
            if (!fits(argument, bound)) error(token, "Type argument '" + argument + "' for '" + generic + "' has to be a " + bound + ".");
        }
    }

    /** Whether a value of one type can be stored in a variable of another */
    public boolean fits(Type type, Type target) {
        if (type == UNKNOWN || target == UNKNOWN || type.equals(target)) return true;
        if (type instanceof Reference || target instanceof Reference) return false;
        if (target == OBJECT) return true;
        if (type == NONE) return target instanceof Optional || canBeNone(target);
        if (type instanceof Optional optional) {
            return target instanceof Optional other ? fits(optional.type(), other.type()) : canBeNone(target) && fits(optional.type(), target);
        }
        if (target instanceof Optional optional) return fits(type, optional.type());
        if (type instanceof Generic generic) return generic.bounds().stream().anyMatch(bound -> fits(bound, target));
        return switch (target) {
            case Basic basic -> type == INTEGER && basic == DECIMAL;
            // elements can't be of a subtype, or a list of dogs could get a cat through a variable that says it's of animals
            case Collection other -> type instanceof Collection collection && collection.kind().equals(other.kind()) && isSameArguments(collection.elements(), other.elements());
            case Named named -> type instanceof Named own && isSubtype(own.definition(), named.definition())
                    && (own.definition() != named.definition() || own.arguments().isEmpty() || named.arguments().isEmpty() || isSameArguments(own.arguments(), named.arguments()));
            case Function function -> type instanceof Function own && isSameFunction(own, function);
            default -> false;
        };
    }

    // Whether a function can be called as one of another type. The parameter names count, as they're what its arguments are passed by.
    // Integers don't become decimals on the way, and a returned value can be ignored
    private boolean isSameFunction(Function function, Function target) {
        if (function.parameters().size() != target.parameters().size()) return false;
        for (int i = 0; i < function.parameters().size(); i++) {
            Parameter own = function.parameters().get(i);
            Parameter other = target.parameters().get(i);
            if (own.name() != null && other.name() != null && !own.name().equals(other.name())) return false;
            if (!fitsOperand(other.type(), own.type(), false)) return false;
        }
        return target.returnType() == NONE || fitsOperand(function.returnType(), target.returnType(), false);
    }

    private boolean isSameArguments(List<Type> types, List<Type> others) {
        for (int i = 0; i < types.size(); i++) {
            if (!types.get(i).equals(others.get(i)) && !(fits(types.get(i), others.get(i)) && fits(others.get(i), types.get(i)))) return false;
        }
        return true;
    }

    // Numbers, booleans, strings and own types always have a value
    public static boolean canBeNone(Type type) {
        return switch (type) {
            case Basic basic -> basic == RANGE || basic == OBJECT || basic == NONE || basic == UNKNOWN;
            case Named named -> !(named.definition().statement instanceof TypeStatement);
            case Generic generic -> generic.bounds().stream().anyMatch(TypeChecker::canBeNone);
            case Reference reference -> false;
            default -> true;
        };
    }

    /** The type that fits both, for values that come from one of several branches */
    private Type join(Type first, Type second) {
        if (first == null || fits(first, second)) return second;
        if (fits(second, first)) return first;
        if (first == NONE) return optional(second);
        if (second == NONE) return optional(first);
        return OBJECT;
    }

    private static boolean isNumber(Type type) {
        return type == INTEGER || type == DECIMAL || type == UNKNOWN;
    }

    private static Type substitute(Type type, Map<GenericParameter, Type> arguments) {
        if (arguments.isEmpty()) return type;
        return switch (type) {
            case Generic generic -> arguments.getOrDefault(generic.parameter(), type);
            case Optional optional -> optional(substitute(optional.type(), arguments));
            case Collection collection -> new Collection(collection.kind(), substitute(collection.elements(), arguments));
            case Named named -> new Named(named.definition(), substitute(named.arguments(), arguments));
            case Function function -> new Function(
                    function.parameters().stream().map(parameter -> new Parameter(parameter.name(), substitute(parameter.type(), arguments), parameter.isOptional())).toList(),
                    substitute(function.returnType(), arguments), function.generics(), function.nativeSignature());
            default -> type;
        };
    }

    private static List<Type> substitute(List<Type> types, Map<GenericParameter, Type> arguments) {
        return types.stream().map(type -> substitute(type, arguments)).toList();
    }

    /** Works out what the generics in a parameter's type have to be for an argument of a type */
    private void infer(Type parameter, Type argument, Map<GenericParameter, Type> arguments) {
        if (parameter instanceof Generic generic && arguments.containsKey(generic.parameter())) {
            Type known = arguments.get(generic.parameter());
            if (known == UNKNOWN || fits(known, argument)) arguments.put(generic.parameter(), argument);
        } else if (parameter instanceof Optional optional) {
            if (argument != NONE) infer(optional.type(), argument instanceof Optional other ? other.type() : argument, arguments);
        } else if (parameter instanceof Collection collection && argument instanceof Collection other && collection.kind().equals(other.kind())) {
            for (int i = 0; i < collection.elements().size(); i++) infer(collection.elements().get(i), other.elements().get(i), arguments);
        } else if (parameter instanceof Named named && argument instanceof Named other && named.arguments().size() == other.arguments().size()) {
            for (int i = 0; i < named.arguments().size(); i++) infer(named.arguments().get(i), other.arguments().get(i), arguments);
        } else if (parameter instanceof Function function && argument instanceof Function other && function.parameters().size() == other.parameters().size()) {
            for (int i = 0; i < function.parameters().size(); i++) infer(function.parameters().get(i).type(), other.parameters().get(i).type(), arguments);
            infer(function.returnType(), other.returnType(), arguments);
        }
    }

    private static Map<GenericParameter, Type> unknown(List<GenericParameter> generics) {
        Map<GenericParameter, Type> arguments = new IdentityHashMap<>();
        for (GenericParameter generic : generics) arguments.put(generic, UNKNOWN);
        return arguments;
    }

    private Type nativeType(TVType type, NativeClass owner) {
        if (type == null) return NONE;
        TVType.ResolvedType resolved = type.resolve(owner, nativeClasses);
        return resolved.nativeClass() == null ? nativeType(resolved.tokenType()) : new Named(declaredNative(resolved.namedType()), List.of());
    }

    private static Type nativeType(TokenType type) {
        return switch (type) {
            case TYPE_INTEGER -> INTEGER;
            case TYPE_DECIMAL -> DECIMAL;
            case TYPE_BOOLEAN -> BOOLEAN;
            case TYPE_STRING -> STRING;
            case TYPE_RANGE -> RANGE;
            case NONE -> NONE;
            default -> UNKNOWN;
        };
    }

    // The script's own declaration of a native class can add members to it
    private Definition declaredNative(String name) {
        Definition visible = find(context.script, name);
        if (visible != null && nativeClass(visible) != null && visible.script != NATIVE_SCRIPT) return visible;
        for (Script script : definitions.scripts.values()) {
            Definition definition = script.definitions.get(name);
            if (definition != null && nativeClass(definition) != null) return definition;
        }
        return nativeDefinitions.get(name);
    }

    public Type variableType(VarStatement variable, Script script, Definition owner) {
        Type known = variableTypes.get(variable);
        if (known != null) return known;
        Type type = UNKNOWN;
        if (!isInferred(variable)) {
            type = resolveType(variable.type().lexeme(), variable.type(), script, owner == null ? List.of() : generics(owner));
        } else if (variable.initializer() == null) {
            error(variable.name(), "Type inference requires an initializer.");
        } else {
            variableTypes.put(variable, UNKNOWN); // in case it uses itself
            type = in(new Context(script, owner, owner == null ? List.of() : generics(owner), null), () -> inferType(variable));
        }
        variableTypes.put(variable, type);
        return type;
    }

    private static boolean isInferred(VarStatement variable) {
        return variable.type().type() == TokenType.VAR || variable.type().type() == TokenType.CONST;
    }

    private Type inferType(VarStatement variable) {
        Type type = check(variable.initializer());
        if (type == NONE) error(variable.name(), "Cannot infer type from none.");
        if (type instanceof Reference) error(variable.name(), "A " + type + " can't be stored in a variable.");
        return type == NONE || type instanceof Reference ? UNKNOWN : type;
    }

    // ---- members

    private Function functionType(List<FunctionStatement.Parameter> parameters, Type returnType, Script script, List<GenericParameter> outer, List<GenericParameter> own) {
        List<GenericParameter> generics = concat(outer, own);
        return new Function(parameters.stream().map(parameter -> new Parameter(parameter.name().lexeme(),
                resolveType(parameter.type().lexeme(), parameter.type(), script, generics), parameter.defaultValue() != null)).toList(), returnType, own, null);
    }

    public Function functionType(FunctionStatement function, Script script, List<GenericParameter> outer) {
        return functionType(function.parameters(), returnType(function.returnType(), script, concat(outer, function.genericParameters())), script, outer, function.genericParameters());
    }

    private Function nativeFunctionType(List<NativeClass.Parameter> parameters, TVType returnType, NativeClass owner) {
        return new Function(parameters.stream().map(parameter -> new Parameter(parameter.name(), nativeType(parameter.type(), owner), false)).toList(),
                nativeType(returnType, owner), List.of(), null);
    }

    /** A member of objects of a class, type or trait, or with isShared, of the class itself. The constants of a trait belong to the trait */
    public Member findMember(Definition definition, String name, boolean isShared) {
        for (VarStatement field : fields(definition)) {
            if (field.name().lexeme().equals(name) && (field.isShared() || isTrait(definition)) == isShared) {
                return new Member(definition, field.visibility(), variableType(field, definition.script, definition), field, null);
            }
        }
        for (FunctionStatement method : methods(definition, isShared)) {
            if (method.name().lexeme().equals(name)) {
                return new Member(definition, method.visibility(), functionType(method, definition.script, generics(definition)), null, method);
            }
        }
        if (isShared && definition.statement instanceof EnumStatement stmt) {
            for (EnumStatement.Value value : stmt.values()) {
                if (!value.name().lexeme().equals(name)) continue;
                return new Member(definition, null, new Named(definition, List.of()), new VarStatement(stmt.name(), value.name(), null, true, null, true), null);
            }
        }
        NativeClass nativeClass = nativeClass(definition);
        if (nativeClass != null) {
            Type type = null;
            if (isShared && nativeClass.constants().containsKey(name)) type = nativeType(nativeClass.constants().get(name).type(), nativeClass);
            if (!isShared && nativeClass.properties().containsKey(name)) type = nativeType(nativeClass.properties().get(name).type(), nativeClass);
            if (nativeClass.methods().containsKey(name) && nativeClass.methods().get(name).isShared() == isShared) {
                type = nativeFunctionType(nativeClass.methods().get(name).parameters(), nativeClass.methods().get(name).returnType(), nativeClass);
            }
            if (type != null) return new Member(definition, null, type, null, null);
        }
        return findInherited(definition, name, isShared);
    }

    private Member findInherited(Definition definition, String name, boolean isShared) {
        Member found = null;
        for (Named parent : parents(definition)) {
            if (isShared && isTrait(parent.definition()) && !isTrait(definition)) continue;
            Member member = findMember(parent.definition(), name, isShared);
            if (member != null && (found == null || found.isAbstract())) found = member;
        }
        if (found == null || generics(found.owner()).isEmpty()) return found;
        return new Member(found.owner(), found.visibility(), substitute(found.type(), unknown(generics(found.owner()))), found.field(), found.method());
    }

    // Every value has these, see Interpreter.universalMember
    private static Function universalMember(String name) {
        return switch (name) {
            case "equals" -> Type.function(BOOLEAN, new Parameter(null, OBJECT, false));
            case "hashCode" -> Type.function(INTEGER);
            case "toString" -> Type.function(STRING);
            default -> null;
        };
    }

    private static Type collectionMember(Collection collection, String name) {
        Type first = collection.elements().getFirst();
        Type last = collection.elements().getLast();
        Parameter element = new Parameter(null, first, false);
        if (name.equals("size")) return INTEGER;
        if (name.equals("clear")) return Type.function(NONE);
        return switch (collection.kind() + "." + name) {
            case "list.add", "set.add" -> Type.function(NONE, element);
            case "list.contains", "set.contains", "set.remove", "map.containsKey" -> Type.function(BOOLEAN, element);
            case "list.insert" -> Type.function(NONE, new Parameter(null, INTEGER, false), element);
            case "list.remove" -> Type.function(first, new Parameter(null, INTEGER, false));
            case "list.pop" -> Type.function(first);
            case "list.reverse" -> Type.function(NONE);
            case "map.put" -> Type.function(NONE, element, new Parameter(null, last, false));
            case "map.remove" -> Type.function(last, element);
            case "map.get" -> Type.function(canBeNone(last) ? last : optional(last), element);
            case "map.containsValue" -> Type.function(BOOLEAN, new Parameter(null, last, false));
            case "map.keys" -> Type.function(new Collection("list", List.of(first)));
            case "map.values" -> Type.function(new Collection("list", List.of(last)));
            default -> null;
        };
    }

    private void checkAccess(Member member, Token name) {
        if (member.visibility() == null || context.owner == member.owner()) return;
        TokenType visibility = member.visibility().type();
        if (visibility != TokenType.PRIVATE && Definitions.isVisible(context.script, member.owner().script, visibility)) return;
        if (visibility == TokenType.PROTECTED && context.owner != null && isSubtype(context.owner, member.owner())) return;
        error(name, "Cannot access " + visibility.name().toLowerCase() + " " + (member.isMethod() ? "method" : "field") + " '" + name.lexeme()
                + "' from " + (visibility == TokenType.PRIVATE ? "outside class '" + member.owner().name() + "'." : "here."));
    }

    // Null after reporting that there isn't one
    private Member memberOf(Type type, Expression object, Token name) {
        String missing = "Undefined property '" + name.lexeme() + "' on " + (object instanceof ThisExpression ? "'this'" : type) + ".";
        switch (type) {
            case Named named -> {
                Member member = findMember(named.definition(), name.lexeme(), false);
                if (member != null) {
                    checkAccess(member, name);
                    return member;
                }
                if (findMember(named.definition(), name.lexeme(), true) != null && !isTrait(named.definition())) {
                    missing = "'" + name.lexeme() + "' is shared, so use it through the class: " + named.definition().name() + "." + name.lexeme();
                }
            }
            case Reference reference -> {
                Definition definition = reference.definition();
                Member member = findMember(definition, name.lexeme(), true);
                if (member != null) {
                    checkAccess(member, name);
                    return member;
                }
                missing = findMember(definition, name.lexeme(), false) != null
                        ? "'" + name.lexeme() + "' belongs to each " + definition.name() + ", not to the class. Use it through an object."
                        : "Undefined " + (isTrait(definition) ? "trait constant" : isEnum(definition) ? definition.name() : "shared member") + " '" + name.lexeme() + "'.";
            }
            case Generic generic -> {
                for (Type bound : generic.bounds()) {
                    Member member = bound instanceof Named named ? findMember(named.definition(), name.lexeme(), false) : null;
                    if (member != null) {
                        checkAccess(member, name);
                        return member;
                    }
                }
            }
            case Optional optional -> {
                if (canBeNone(optional.type())) return memberOf(optional.type(), object, name);
                missing = "This is " + optional + ", so it could be none. Use '?.' to get none from it then, or 'if ... ? name:' to name the value if there is one.";
            }
            case Collection collection -> {
                Type member = collectionMember(collection, name.lexeme());
                if (member != null) return new Member(null, null, member, null, null);
            }
            default -> {}
        }
        Function universal = type instanceof Reference ? null : universalMember(name.lexeme());
        if (universal != null) return new Member(null, null, universal, null, null);
        error(name, missing);
        return null;
    }

    // The type of a member for this object in particular: T is integer for a Box<integer>
    private Type memberType(Member member, Type object) {
        if (object instanceof Optional optional) object = optional.type();
        if (!(object instanceof Named named) || member.owner() != named.definition()) return member.type();
        List<GenericParameter> generics = generics(named.definition());
        Map<GenericParameter, Type> arguments = unknown(generics);
        for (int i = 0; i < generics.size() && !named.arguments().isEmpty(); i++) arguments.put(generics.get(i), named.arguments().get(i));
        return substitute(member.type(), arguments);
    }

    // ---- statements

    @Override
    public Boolean visitBlockStatement(BlockStatement stmt) {
        return checkScoped(() -> checkAll(stmt.statements()));
    }

    @Override
    public Boolean visitExpressionStatement(ExpressionStatement stmt) {
        check(stmt.expression());
        return true;
    }

    @Override
    public Boolean visitPrintStatement(PrintStatement stmt) {
        check(stmt.expression());
        return true;
    }

    @Override
    public Boolean visitPassStatement(PassStatement stmt) {
        return true;
    }

    // Runs alternatives of which one is executed. Only what all of the ones that get past it have set is set after it
    private boolean checkBranches(List<Supplier<Boolean>> branches) {
        Set<Object> before = context.assigned;
        Set<Object> after = null;
        for (Supplier<Boolean> branch : branches) {
            context.assigned = identitySet();
            context.assigned.addAll(before);
            if (!branch.get()) continue;
            if (after == null) after = context.assigned;
            else after.retainAll(context.assigned);
        }
        if (after != null) context.assigned = after;
        return after != null;
    }

    @Override
    public Boolean visitIfStatement(IfStatement stmt) {
        checkCondition(stmt.condition(), stmt.keyword());
        // if value is Type -> alias: and if value ? alias:
        Token alias = stmt.condition() instanceof TypeBinaryExpression test ? test.alias() : stmt.condition() instanceof PresentExpression test ? test.alias() : null;
        Type aliasType = alias == null ? null : stmt.condition() instanceof TypeBinaryExpression test ? resolveType(test.typeName())
                : Type.present(checkOptional(((PresentExpression) stmt.condition()).value()));
        return checkBranches(List.of(() -> checkScoped(() -> {
            assume(stmt.condition(), true);
            if (alias != null) context.assigned.add(declare(alias, aliasType, true));
            return check(stmt.thenBranch());
        }), () -> {
            assume(stmt.condition(), false);
            return stmt.elseBranch() == null || check(stmt.elseBranch());
        }));
    }

    // The body of a loop might not run, so what it sets isn't certain to be set after it
    private boolean checkLoop(Supplier<Boolean> body) {
        boolean outerBreak = context.hasBreak;
        context.hasBreak = false;
        context.loopDepth++;
        Set<Object> before = context.assigned;
        Set<Object> outerCleared = cleared;
        cleared = identitySet();
        do {
            context.assigned = identitySet();
            context.assigned.addAll(before);
            body.get();
        } while (before.removeAll(cleared)); // what the body sets to none can already be none when it starts again
        outerCleared.addAll(cleared);
        cleared = outerCleared;
        context.assigned = before;
        context.loopDepth--;
        boolean hasBreak = context.hasBreak;
        context.hasBreak = outerBreak;
        return hasBreak;
    }

    @Override
    public Boolean visitWhileStatement(WhileStatement stmt) {
        Set<Object> outerReads = reads;
        reads = identitySet();
        checkCondition(stmt.condition(), stmt.keyword());
        Set<Object> conditionVariables = reads;
        reads = outerReads;
        reads.addAll(conditionVariables);

        Set<Object> outerWrites = writes;
        writes = identitySet();
        boolean[] completes = {true};
        boolean hasBreak = checkLoop(() -> {
            assume(stmt.condition(), true);
            return completes[0] = check(stmt.body());
        });
        checkCondition(stmt.condition(), stmt.keyword()); // again, as the body can set what it uses to none
        if (!hasBreak) assume(stmt.condition(), false);
        boolean isEndless = stmt.condition() instanceof LiteralExpression literal && Boolean.TRUE.equals(literal.value());
        if (isEndless && !hasBreak && completes[0]) {
            reporter.warning(stmt.keyword(), "Potential infinite loop: constant true condition.");
        } else if (!conditionVariables.isEmpty() && !hasBreak && completes[0] && Collections.disjoint(conditionVariables, writes)) {
            reporter.warning(stmt.keyword(), "Potential infinite loop: condition variables are not mutated in the loop body.");
        }
        outerWrites.addAll(writes);
        writes = outerWrites;
        return !isEndless || hasBreak;
    }

    @Override
    public Boolean visitForStatement(ForStatement stmt) {
        Type iterable = check(stmt.range());
        List<Type> elements = switch (iterable) {
            case Collection collection -> collection.elements();
            case Basic basic when basic == RANGE -> List.of(INTEGER);
            case Basic basic when basic == UNKNOWN -> List.of(UNKNOWN, UNKNOWN);
            default -> {
                error(stmt.keyword(), "For loop expects a range or collection, but got " + iterable + ".");
                yield List.of(UNKNOWN, UNKNOWN);
            }
        };
        if (stmt.valueName() != null && elements.size() < 2) {
            error(stmt.keyword(), (iterable == RANGE ? "Range" : "List and set") + " iteration supports only a single loop variable.");
        }
        checkLoop(() -> checkScoped(() -> {
            if (stmt.name() != null) declareElement(stmt.type(), stmt.name(), elements.getFirst());
            if (stmt.valueName() != null) declareElement(stmt.valueType(), stmt.valueName(), elements.getLast());
            return check(stmt.body());
        }));
        return true;
    }

    private void declareElement(Token typeToken, Token name, Type element) {
        Type type = typeToken.type() == TokenType.VAR ? element : resolveType(typeToken);
        checkFits(element, type, name);
        context.assigned.add(declare(name, type, false));
    }

    @Override
    public Boolean visitBreakStatement(BreakStatement stmt) {
        if (context.loopDepth == 0) error(stmt.keyword(), "Cannot use 'break' outside of a loop.");
        context.hasBreak = true;
        return false;
    }

    @Override
    public Boolean visitContinueStatement(ContinueStatement stmt) {
        if (context.loopDepth == 0) error(stmt.keyword(), "Cannot use 'continue' outside of a loop.");
        return false;
    }

    private void checkPatterns(Token keyword, Type condition, List<Expression> patterns) {
        for (Expression pattern : patterns) {
            Type type = check(pattern);
            if (type == RANGE && isNumber(condition) || fits(type, condition) || fits(condition, type)) continue;
            error(keyword, "Pattern type " + type + " is not compatible with condition type " + condition + ".");
        }
    }

    @Override
    public Boolean visitMatchStatement(MatchStatement stmt) {
        Type condition = check(stmt.condition());
        List<Supplier<Boolean>> branches = new ArrayList<>();
        for (MatchStatement.Case matchCase : stmt.cases()) {
            checkPatterns(stmt.keyword(), condition, matchCase.patterns());
            branches.add(() -> check(matchCase.branch()));
        }
        if (stmt.defaultBranch() != null) branches.add(() -> check(stmt.defaultBranch()));
        else if (!hasEveryValue(condition, stmt.cases().stream().flatMap(matchCase -> matchCase.patterns().stream()).toList())) {
            error(stmt.keyword(), "Match statement must be exhaustive. Add a 'default' case.");
        }
        return checkBranches(branches);
    }

    // A match on an enum doesn't need a default when it has a case for each value
    private static boolean hasEveryValue(Type condition, List<Expression> patterns) {
        if (!(condition instanceof Named named) || !(named.definition().statement instanceof EnumStatement stmt)) return false;
        Set<String> names = new HashSet<>();
        for (Expression pattern : patterns) {
            if (pattern instanceof GetExpression value) names.add(value.name().lexeme());
        }
        return stmt.values().stream().allMatch(value -> names.contains(value.name().lexeme()));
    }

    @Override
    public Boolean visitImportStatement(ImportStatement stmt) {
        return true; // see Definitions.resolveImports
    }

    private Local declare(Token name, Type type, boolean isConst) {
        Local local = new Local(type, isConst, context);
        locals.put(name, local);
        if (findLocal(name.lexeme()) != null) error(name, "Variable '" + name.lexeme() + "' is already defined in this function.");
        context.scopes.getLast().put(name.lexeme(), local);
        return local;
    }

    private Local findLocal(String name) {
        for (Map<String, Local> scope : context.scopes.reversed()) {
            if (scope.containsKey(name)) return scope.get(name);
        }
        return null;
    }

    @Override
    public Boolean visitVarStatement(VarStatement stmt) {
        Type type;
        if (isInferred(stmt)) {
            if (stmt.initializer() == null) error(stmt.name(), "Type inference requires an initializer.");
            type = stmt.initializer() == null ? UNKNOWN : inferType(stmt);
        } else {
            type = resolveType(stmt.type());
            if (type == NONE) error(stmt.type(), "A variable can't be of type none.");
            if (stmt.initializer() != null) check(stmt.initializer(), type, stmt.name());
        }
        if (context.scopes.isEmpty()) {
            variableTypes.put(stmt, type);
            loadedVariables.add(stmt);
        } else {
            Local local = declare(stmt.name(), type, stmt.isConst());
            if (stmt.initializer() != null) context.assigned.add(local);
        }
        return true;
    }

    @Override
    public Boolean visitFunctionStatement(FunctionStatement stmt) {
        Local local = context.scopes.isEmpty() ? null : declare(stmt.name(), functionType(stmt, context.script, context.generics), true);
        if (local != null) context.assigned.add(local);
        checkFunction(stmt, new Context(context, stmt.genericParameters()));
        if (local != null) local.isAssigned = local.isCaptured; // it calls itself, before it's stored
        return true;
    }

    private void checkFunction(FunctionStatement function, Context inner) {
        in(inner, () -> {
            function.genericParameters().forEach(generic -> generic(generic, inner.script));
            inner.returnType = returnType(function.returnType(), inner.script, inner.generics);
            return checkBody(function.name(), function.parameters(), function.body());
        });
    }

    private Void checkBody(Token name, List<FunctionStatement.Parameter> parameters, Statement body) {
        checkScoped(() -> {
            for (FunctionStatement.Parameter parameter : parameters) {
                Type type = resolveType(parameter.type());
                if (parameter.defaultValue() != null) withoutThis(() -> check(parameter.defaultValue(), type, parameter.name()));
                context.assigned.add(declare(parameter.name(), type, false));
            }
            if (body == null) return true;
            boolean completes = check(body);
            if (completes && context.constFields != null) checkConstFields(name);
            if (completes && context.returnType != null && context.returnType != NONE && context.returnType != UNKNOWN) {
                error(name, "'" + name.lexeme() + "' has to return a value of type " + context.returnType + ", but can end without a return.");
            }
            return completes;
        });
        return null;
    }

    // Until super(...) ran there's no object yet, so what a constructor passes to it can't use this
    private void withoutThis(Runnable check) {
        Type thisType = context.thisType;
        if (context.constFields != null) context.thisType = null;
        check.run();
        context.thisType = thisType;
    }

    private void checkConstFields(Token token) {
        for (VarStatement field : context.constFields) {
            if (!context.assigned.contains(field)) {
                error(token, "The constructor has to set '" + field.name().lexeme() + "', because it's const and has no value.");
            }
        }
    }

    @Override
    public Boolean visitReturnStatement(ReturnStatement stmt) {
        if (context.constFields != null) checkConstFields(stmt.keyword());
        Type expected = context.returnType;
        if (stmt.value() == null) {
            if (expected != null && expected != NONE) error(stmt.keyword(), "Function must return a value of type " + expected + ".");
        } else if (expected == NONE) {
            Type type = check(stmt.value());
            if (type != NONE) error(stmt.keyword(), "This function doesn't return anything. Add '-> " + type + "' to it to return this value.");
        } else if (expected != null) {
            check(stmt.value(), expected, stmt.keyword());
        } else {
            error(stmt.keyword(), "Cannot use 'return' outside of a function.");
        }
        return false;
    }

    // ---- classes, types and traits

    private Type thisType(Definition definition) {
        return new Named(definition, generics(definition).stream().map(generic -> (Type) generic(generic, definition.script)).toList());
    }

    private void checkMembers(Definition definition) {
        Type thisType = thisType(definition);
        Context fieldContext = new Context(definition.script, definition, generics(definition), null);
        Set<String> names = new HashSet<>();
        for (VarStatement field : fields(definition)) {
            if (!names.add(field.name().lexeme())) reportDuplicate(field.name(), definition);
            Member inherited = findInherited(definition, field.name().lexeme(), field.isShared());
            if (inherited != null && !isTrait(inherited.owner())) {
                error(field.name(), "'" + field.name().lexeme() + "' is already a member of " + inherited.owner().name() + ".");
            }
            Type type = variableType(field, definition.script, definition);
            if (field.initializer() != null && !isInferred(field)) in(fieldContext, () -> check(field.initializer(), type, field.name()));
        }
        for (boolean isShared : new boolean[]{false, true}) {
            for (FunctionStatement method : methods(definition, isShared)) {
                if (!names.add(method.name().lexeme())) reportDuplicate(method.name(), definition);
                if (!isShared) checkOverride(definition, method);
                else if (method.isOverride()) error(method.name(), "Shared methods can't override anything.");
                if (method.body() == null && !isTrait(definition)) error(method.name(), "Method '" + method.name().lexeme() + "' needs a body.");
                checkFunction(method, new Context(definition.script, definition, concat(generics(definition), method.genericParameters()), isShared ? null : thisType));
            }
        }
        if (!isTrait(definition)) checkTraits(definition);
        if (names.contains("equals") && !names.contains("hashCode") && methods(definition, false).stream().anyMatch(method -> method.name().lexeme().equals("equals"))) {
            error(definition.statement.name(), "'" + definition.name() + "' overrides 'equals', so it must also override 'hashCode'. Equal objects have to have the same one.");
        }
    }

    private void reportDuplicate(Token name, Definition definition) {
        error(name, "'" + name.lexeme() + "' is already defined in " + definition.name() + ".");
    }

    private void checkOverride(Definition definition, FunctionStatement method) {
        String name = method.name().lexeme();
        Member inherited = findInherited(definition, name, false);
        if (inherited == null && universalMember(name) != null) inherited = new Member(null, null, universalMember(name), null, null);
        if (inherited != null && inherited.visibility() != null && inherited.visibility().type() == TokenType.PRIVATE) {
            error(method.name(), "'" + name + "' is already a private method of " + inherited.owner().name() + ", so this needs another name.");
            return;
        }
        if (inherited == null) {
            if (method.isOverride()) error(method.name(), "'" + name + "' is marked with override, but there's nothing with that name to override.");
            return;
        }
        String from = inherited.owner() == null ? "" : " from " + inherited.owner().name();
        if (!(inherited.type() instanceof Function expected) || !inherited.isMethod()) {
            error(method.name(), "'" + name + "' is already a field" + from + ".");
            return;
        }
        if (!method.isOverride()) error(method.name(), "'" + name + "' replaces the method" + from + " with the same name, so it has to be marked with override.");

        // callers only know the overridden method, and can pass arguments by name or in order
        Function type = functionType(method, definition.script, generics(definition));
        boolean isSame = type.parameters().size() == expected.parameters().size() && fitsOperand(type.returnType(), expected.returnType(), false);
        for (int i = 0; isSame && i < type.parameters().size(); i++) {
            Parameter own = type.parameters().get(i);
            Parameter other = expected.parameters().get(i);
            isSame = (other.name() == null || other.name().equals(own.name())) && fitsOperand(other.type(), own.type(), false) && (own.isOptional() || !other.isOptional());
        }
        if (!isSame) error(method.name(), "'" + name + "' has to have the same parameters and return type as the method it overrides" + from + ".");
    }

    private void checkTraits(Definition definition) {
        Map<String, Set<Definition>> providers = new LinkedHashMap<>();
        for (Named parent : parents(definition)) {
            if (isTrait(parent.definition())) collectProviders(parent.definition(), providers);
        }
        providers.forEach((name, traits) -> {
            Member member = findMember(definition, name, false);
            boolean isOwn = member.owner() == definition;
            if (member.isAbstract()) {
                error(definition.statement.name(), "'" + definition.name() + "' must implement method '" + name + "' from trait " + member.owner().name() + ".");
            } else if (!isOwn && isTrait(member.owner()) && traits.size() > 1) {
                error(definition.statement.name(), "'" + definition.name() + "' must override method '" + name + "' because it is provided by multiple traits: "
                        + String.join(", ", traits.stream().map(Definition::name).toList()) + ".");
            }
        });
    }

    // The traits that define each method, without ones whose method another of them overrides
    private void collectProviders(Definition trait, Map<String, Set<Definition>> providers) {
        for (FunctionStatement method : methods(trait, false)) {
            Set<Definition> known = providers.computeIfAbsent(method.name().lexeme(), name -> new LinkedHashSet<>());
            known.removeIf(other -> isSubtype(trait, other));
            if (known.stream().noneMatch(other -> isSubtype(other, trait))) known.add(trait);
        }
        for (Named parent : parents(trait)) collectProviders(parent.definition(), providers);
    }

    @Override
    public Boolean visitClassStatement(ClassStatement stmt) {
        Definition definition = definitionOf(stmt);
        if (definition == null) return true;
        if (stmt.isNative()) {
            NativeClass nativeClass = nativeClass(definition);
            if (nativeClass == null) {
                error(stmt.name(), "'" + stmt.name().lexeme() + "' not defined as a native class type on the global environment.");
                return true;
            }
            for (FunctionStatement method : stmt.methods()) {
                if (nativeClass.methods().containsKey(method.name().lexeme())) {
                    error(method.name(), "Native class '" + stmt.name().lexeme() + "' cannot override native member '" + method.name().lexeme() + "'.");
                }
            }
        }
        checkMembers(definition);
        if (!stmt.isNative()) checkConstructors(definition, stmt);
        return true;
    }

    private void checkConstructors(Definition definition, ClassStatement stmt) {
        List<VarStatement> constFields = stmt.fields().stream().filter(field -> field.isConst() && !field.isShared() && field.initializer() == null).toList();
        Definition superclass = superclass(definition);
        boolean needsSuper = superclass != null && nativeClass(superclass) == null && fittingConstructors(superclass, List.of()).isEmpty();
        if (stmt.constructors().isEmpty()) {
            if (needsSuper) error(stmt.name(), "'" + stmt.name().lexeme() + "' needs a constructor that calls super(...), because every constructor of " + superclass.name() + " has parameters.");
            for (VarStatement field : constFields) error(field.name(), "'" + field.name().lexeme() + "' is const, so it needs a value here or from a constructor.");
        }
        Set<Set<String>> parameterNames = new HashSet<>();
        for (FunctionStatement constructor : stmt.constructors()) {
            Set<String> names = new HashSet<>();
            constructor.parameters().forEach(parameter -> names.add(parameter.name().lexeme()));
            if (!parameterNames.add(names)) error(constructor.name(), "Another constructor has the same parameter names, so they can't be told apart.");
            Context inner = new Context(definition.script, definition, generics(definition), thisType(definition));
            inner.constFields = constFields;
            inner.superCall = AstUtils.superConstructorCall(constructor.body());
            if (needsSuper && inner.superCall == null) {
                error(constructor.name(), "The constructor has to start with super(...), because every constructor of " + superclass.name() + " has parameters.");
            }
            checkFunction(constructor, inner);
        }
    }

    // Null for one inside a block, which the parser allows
    private Definition definitionOf(VisibleElement statement) {
        Definition definition = context.script.definitions.get(statement.name().lexeme());
        if (definition != null && definition.statement == statement) return definition;
        if (!context.scopes.isEmpty()) error(statement.name(), "Classes, types and traits can't be defined inside of other code.");
        return null;
    }

    @Override
    public Boolean visitTraitStatement(TraitStatement stmt) {
        Definition definition = definitionOf(stmt);
        if (definition != null) checkMembers(definition);
        return true;
    }

    @Override
    public Boolean visitTypeStatement(TypeStatement stmt) {
        Definition definition = definitionOf(stmt);
        if (definition == null) return true;
        checkMembers(definition);
        for (FunctionStatement operator : stmt.operators()) {
            List<String> names = operator.parameters().stream().map(parameter -> parameter.name().lexeme()).toList();
            if (operator.name().lexeme().equals("negative")) {
                if (!names.equals(List.of("right"))) error(operator.name(), "Operator parameter must be named right.");
            } else if (!names.equals(List.of("left", "right"))) {
                error(operator.name(), "Operator parameters must be named left and right.");
            }
            if (operator.name().lexeme().equals("compare") && !operator.returnType().lexeme().equals("decimal")) {
                error(operator.name(), "Operator compare must return decimal.");
            }
            checkFunction(operator, new Context(definition.script, definition, generics(definition), null));
        }
        return true;
    }

    @Override
    public Boolean visitEnumStatement(EnumStatement stmt) {
        Definition definition = definitionOf(stmt);
        if (definition == null) return true;
        Set<String> names = new HashSet<>();
        List<Parameter> parameters = fieldParameters(stmt.fields(), definition.script, definition);
        in(new Context(definition.script, definition, List.of(), null), () -> {
            for (VarStatement field : stmt.fields()) {
                if (field.initializer() != null) check(field.initializer(), variableType(field, definition.script, definition), field.name());
            }
            for (EnumStatement.Value value : stmt.values()) {
                String name = value.name().lexeme();
                if (!names.add(name)) reportDuplicate(value.name(), definition);
                if (!name.equals(name.toUpperCase())) error(value.name(), "Enum values are written in capitals: " + name.toUpperCase() + ".");
                checkArguments(value.name(), parameters, value.arguments(), Map.of(), null);
            }
            return null;
        });
        return true;
    }

    @Override
    public Boolean visitConstraintStatement(ConstraintStatement stmt) {
        bounds(context.script, stmt.superclassConstraint(), stmt.traitConstraints(), new HashSet<>());
        return true;
    }

    // ---- events

    @Override
    public Boolean visitEventStatement(EventStatement stmt) {
        if (stmt.isNative()) {
            if (stmt.fields().size() != 1) {
                error(stmt.name(), "Native event must have exactly one field.");
            } else if (!stmt.fields().getFirst().type().lexeme().equals(stmt.name().lexeme())) {
                error(stmt.fields().getFirst().type(), "Native event field type must match the event name.");
            }
            if (!nativeClasses.containsKey(stmt.name().lexeme())) {
                error(stmt.name(), "Unknown native class '" + stmt.name().lexeme() + "' for native event.");
            }
        }
        for (VarStatement field : stmt.fields()) {
            Type type = variableType(field, context.script, null);
            if (field.initializer() != null && !isInferred(field)) check(field.initializer(), type, field.name());
        }
        return true;
    }

    private Definition findEvent(Token name) {
        Definition event = definitions.findEvent(context.script, name.lexeme());
        if (event == null) error(name, "Unknown event '" + name.lexeme() + "'.");
        else if (name.lexeme().contains(".")) definitions.checkAccess(context.script, name, event);
        return event;
    }

    @Override
    public Boolean visitOnStatement(OnStatement stmt) {
        boolean isInitialized = stmt.eventName().lexeme().equals("InitializedEvent");
        Definition event = isInitialized ? null : findEvent(stmt.eventName());
        targets.put(stmt, event);
        Context inner = new Context(context, List.of());
        inner.returnType = NONE;
        in(inner, () -> checkScoped(() -> {
            for (ListenerParameter parameter : stmt.parameters()) {
                Type type = resolveType(parameter.type());
                context.assigned.add(declare(parameter.name(), type, true));
                VarStatement field = event == null ? null : ((EventStatement) event.statement).fields().stream()
                        .filter(other -> other.name().lexeme().equals(parameter.name().lexeme())).findFirst().orElse(null);
                if (field != null) checkFits(variableType(field, event.script, null), type, parameter.name());
                else if (event != null || isInitialized) error(parameter.name(), "'" + stmt.eventName().lexeme() + "' has no field '" + parameter.name().lexeme() + "'.");
                if (parameter.filter() != null) checkCondition(parameter.filter(), parameter.name());
            }
            return check(stmt.body());
        }));
        return true;
    }

    @Override
    public Boolean visitDispatchStatement(DispatchStatement stmt) {
        if (stmt.eventName().lexeme().equals("InitializedEvent")) {
            error(stmt.eventName(), "InitializedEvent runs when a script loads and cannot be dispatched.");
            return true;
        }
        Definition event = findEvent(stmt.eventName());
        targets.put(stmt, event);
        if (event == null) stmt.arguments().forEach(argument -> check(argument.value()));
        else checkArguments(stmt.eventName(), fieldParameters(((EventStatement) event.statement).fields(), event.script, null), stmt.arguments(), Map.of(), null);
        return true;
    }

    // The fields of types and events are their parameters
    public List<Parameter> fieldParameters(List<VarStatement> fields, Script script, Definition owner) {
        return fields.stream().map(field -> new Parameter(field.name().lexeme(), variableType(field, script, owner), field.initializer() != null)).toList();
    }

    // ---- expressions

    private static final Map<TokenType, String> OPERATOR_NAMES = Map.of(TokenType.PLUS, "add", TokenType.MINUS, "subtract", TokenType.STAR, "multiply",
            TokenType.SLASH, "divide", TokenType.PERCENT, "modulo");

    @Override
    public Type visitBinaryExpression(BinaryExpression expr) {
        Type left = check(expr.left());
        Type right = check(expr.right());
        TokenType operator = expr.operator().type();
        String symbol = expr.operator().lexeme();
        boolean isEquality = operator == TokenType.EQUAL_EQUAL || operator == TokenType.BANG_EQUAL;
        boolean isComparison = isEquality || !OPERATOR_NAMES.containsKey(operator);

        switch (operator) {
            case BITAND, BITOR, BITXOR, SHIFTLEFT, SHIFTRIGHT -> {
                if (!fits(left, INTEGER) || !fits(right, INTEGER)) error(expr.operator(), "'" + symbol + "' needs integers, but got " + left + " and " + right + ".");
                return INTEGER;
            }
        }
        if (isOwnType(left) || isOwnType(right)) {
            Operator result = findOperator(isComparison ? "compare" : OPERATOR_NAMES.get(operator), left, right);
            targets.put(expr, result);
            if (result == null && !isEquality) {
                error(expr.operator(), "no operator overload defined for \"" + (isComparison ? "comparison" : OPERATOR_NAMES.get(operator)) + "\" between " + left + " and " + right);
            }
            return isComparison ? BOOLEAN : result == null ? UNKNOWN : result.result();
        }
        if (isEquality) return BOOLEAN;
        if (!isNumber(left) || !isNumber(right)) {
            error(expr.operator(), operator == TokenType.PLUS && (left == STRING || right == STRING)
                    ? "'+' only adds numbers. Put values in a string with curly braces: \"{a}{b}\"."
                    : "'" + symbol + "' needs numbers, but got " + left + " and " + right + ".");
            return isComparison ? BOOLEAN : UNKNOWN;
        }
        if (isComparison) return BOOLEAN;
        return left == DECIMAL || right == DECIMAL ? DECIMAL : left == UNKNOWN ? UNKNOWN : right;
    }

    private static boolean isOwnType(Type type) {
        return type instanceof Named named && named.definition().statement instanceof TypeStatement;
    }

    // An overload from the type on either side, see TVScriptClass.findOperator
    private Operator findOperator(String name, Type left, Type right) {
        for (Type side : new Type[]{left, right}) {
            if (!isOwnType(side)) continue;
            Definition owner = ((Named) side).definition();
            for (boolean widen : new boolean[]{false, true}) {
                for (FunctionStatement operator : ((TypeStatement) owner.statement).operators()) {
                    if (!operator.name().lexeme().equals(name)) continue;
                    List<Type> parameters = operator.parameters().stream().map(parameter -> resolveType(parameter.type(), owner, List.of())).toList();
                    if (fitsOperand(right, parameters.getLast(), widen) && (left == null || fitsOperand(left, parameters.getFirst(), widen))) {
                        return new Operator(owner, operator, resolveType(operator.returnType(), owner, List.of()));
                    }
                }
            }
        }
        return null;
    }

    private boolean fitsOperand(Type type, Type parameter, boolean widen) {
        return fits(type, parameter) && (widen || type != INTEGER || parameter != DECIMAL);
    }

    @Override
    public Type visitGroupingExpression(GroupingExpression expr) {
        return check(expr.expression());
    }

    @Override
    public Type visitLiteralExpression(LiteralExpression expr) {
        return switch (expr.value()) {
            case null -> NONE;
            case Long number -> INTEGER;
            case Double number -> DECIMAL;
            case Boolean bool -> BOOLEAN;
            case String string -> STRING;
            default -> UNKNOWN;
        };
    }

    @Override
    public Type visitLogicalExpression(LogicalExpression expr) {
        boolean isOr = expr.operator().type() == TokenType.OR;
        String symbol = expr.operator().lexeme();
        Type known = check(expr.left());
        Type left = known == BOOLEAN ? known : checkOptional(expr.left());
        Type[] right = new Type[1];
        checkBranches(List.of(() -> {
            if (!isOr && (left instanceof Optional || canBeNone(left))) setPresent(expr.left());
            assume(expr.left(), !isOr);
            right[0] = check(expr.right());
            return true;
        }, () -> true)); // the right side isn't always reached

        if (Type.present(left) == BOOLEAN || left == UNKNOWN && fits(right[0], BOOLEAN)) {
            if (left instanceof Optional) {
                error(expr.operator(), "It's unclear if '" + symbol + "' is about this boolean? being none or being false. Compare it instead: == true is false for none, and != false is true for none.");
            }
            if (!fits(right[0], BOOLEAN)) error(expr.operator(), "Condition must be a boolean, but is " + right[0] + ".");
            return BOOLEAN;
        }
        if (!(left instanceof Optional) && !canBeNone(left)) {
            error(expr.operator(), "'" + symbol + "' needs a boolean or a value that can be none, but got " + left + ".");
            return UNKNOWN;
        }
        optionalOperators.add(expr);
        return isOr ? join(Type.present(left), right[0]) : optional(right[0]);
    }

    @Override
    public Type visitPresentExpression(PresentExpression expr) {
        checkCanBeNone(checkOptional(expr.value()), expr.operator());
        return BOOLEAN;
    }

    @Override
    public Type visitSafeExpression(SafeExpression expr) {
        Type object = checkOptional(expr.object());
        checkCanBeNone(object, expr.value());
        Local value = new Local(Type.present(object), true, context);
        locals.put(expr.value(), value);
        context.scopes.add(Map.of(expr.value().lexeme(), value));
        context.assigned.add(value);
        Type type = check(expr.access());
        context.scopes.removeLast();
        return type == NONE ? NONE : optional(type);
    }

    @Override
    public Type visitUnaryExpression(UnaryExpression expr) {
        if (expr.operator().type() == TokenType.BANG) {
            checkCondition(expr.right(), expr.operator());
            return BOOLEAN;
        }
        Type type = check(expr.right());
        Operator operator = isOwnType(type) ? findOperator("negative", null, type) : null;
        targets.put(expr, operator);
        Type result = operator != null ? operator.result() : !isOwnType(type) && isNumber(type) ? type : null;
        if (result == null) error(expr.operator(), isOwnType(type) ? "no operator overload defined for \"negative\" on " + type : "'-' needs a number, but got " + type + ".");
        return result == null ? UNKNOWN : result;
    }

    @Override
    public Type visitTernaryExpression(TernaryExpression expr) {
        checkCondition(expr.condition(), expr.operator());
        Type[] types = new Type[2];
        checkBranches(List.of(() -> {
            assume(expr.condition(), true);
            types[0] = check(expr.thenBranch());
            return true;
        }, () -> {
            assume(expr.condition(), false);
            types[1] = check(expr.elseBranch());
            return true;
        }));
        return join(types[0], types[1]);
    }

    @Override
    public Type visitInterpolationExpression(InterpolationExpression expr) {
        expr.expressions().forEach(this::check);
        return STRING;
    }

    @Override
    public Type visitVariableExpression(VariableExpression expr) {
        String name = expr.name().lexeme();
        Local local = findLocal(name);
        if (local != null) {
            if (!context.assigned.contains(local)) error(expr.name(), "'" + name + "' has to be given a value before it's used.");
            reads.add(local);
            targets.put(expr, local);
            local.isCaptured |= local.context != context;
            return context.assigned.contains(present(local)) ? Type.present(local.type) : local.type;
        }
        Definition definition = find(context.script, name);
        if (definition != null) {
            targets.put(expr, definition);
            Type type = typeOf(definition, expr.name());
            return definition.statement instanceof VarStatement && context.assigned.contains(present(definition.statement)) ? Type.present(type) : type;
        }
        if (nativeFunctions.containsKey(name)) error(expr.name(), "Native functions must be called with 'native'.");
        else reportUndefined(expr.name());
        return UNKNOWN;
    }

    private void reportUndefined(Token name) {
        Member member = context.owner == null ? null : findMember(context.owner, name.lexeme(), false);
        Member shared = context.owner == null || member != null ? null : findMember(context.owner, name.lexeme(), true);
        error(name, "'" + name.lexeme() + "' is not defined."
                + (member != null ? " Did you mean 'this." + name.lexeme() + "'?" : shared != null ? " Did you mean '" + shared.owner().name() + "." + name.lexeme() + "'?" : ""));
    }

    // What the name of a definition means as a value
    private Type typeOf(Definition definition, Token name) {
        return switch (definition.statement) {
            case VarStatement variable -> {
                if (context.isLoading && definition.script == context.script && !loadedVariables.contains(variable)) {
                    error(name, "'" + definition.name() + "' is used before it's defined. Only functions, classes and the like can be defined below where the script uses them.");
                }
                reads.add(variable);
                yield variableType(variable, definition.script, null);
            }
            case FunctionStatement function -> functionType(function, definition.script, List.of());
            case VisibleElement element when isObjectType(definition) -> new Reference(definition);
            default -> {
                error(name, "'" + definition.name() + "' can't be used as a value.");
                yield UNKNOWN;
            }
        };
    }

    @Override
    public Type visitNativeExpression(NativeExpression expr) {
        return nativeFunction(expr.name());
    }

    private Type nativeFunction(Token name) {
        TVScriptNativeFunction function = nativeFunctions.get(name.lexeme());
        if (function == null) {
            error(name, "'" + name.lexeme() + "' is not a native function.");
            return UNKNOWN;
        }
        return new Function(function.parameters().stream().map(parameter -> new Parameter(parameter.name(), nativeType(parameter.type()), false)).toList(),
                nativeType(function.returnType()), List.of(), function.signature());
    }

    @Override
    public Type visitAssignExpression(AssignExpression expr) {
        String name = expr.name().lexeme();
        Local local = findLocal(name);
        Definition definition = local != null ? null : find(context.script, name);
        if (local == null && definition == null) {
            reportUndefined(expr.name());
            return check(expr.value());
        }
        if (definition != null && !(definition.statement instanceof VarStatement)) {
            error(expr.name(), "'" + name + "' isn't a variable.");
            return check(expr.value());
        }
        if (local != null ? local.isConst : ((VarStatement) definition.statement).isConst()) error(expr.name(), "Cannot assign to constant variable '" + name + "'.");
        Type type = check(expr.value(), local != null ? local.type : variableType((VarStatement) definition.statement, definition.script, null), expr.name());
        Object variable = local != null ? local : definition.statement;
        writes.add(variable);
        targets.put(expr, local != null ? local : definition);
        if (local != null) {
            context.assigned.add(local);
            local.isAssigned = true;
            local.isCaptured |= local.context != context;
        }
        if (type instanceof Optional || type == NONE) {
            context.assigned.remove(present(variable));
            cleared.add(present(variable));
        } else {
            context.assigned.add(present(variable));
        }
        return type;
    }

    @Override
    public Type visitCompoundAssignExpression(CompoundAssignExpression expr) {
        Expression assignment = expr.toAssignment(expr.target(), expr.target());
        targets.put(expr, assignment);
        return check(assignment);
    }

    @Override
    public Type visitRangeExpression(RangeExpression expr) {
        for (Expression bound : new Expression[]{expr.start(), expr.end()}) {
            Type type = bound == null ? INTEGER : check(bound);
            if (!fits(type, INTEGER)) error(expr.operator(), "Range bounds must be integers, but got " + type + ".");
        }
        return RANGE;
    }

    @Override
    public Type visitMatchExpression(MatchExpression expr) {
        Type condition = check(expr.condition());
        Type result = null;
        for (MatchExpression.Case matchCase : expr.cases()) {
            checkPatterns(expr.keyword(), condition, matchCase.patterns());
            result = joinBranch(expr.keyword(), result, check(matchCase.branch()));
        }
        if (expr.defaultBranch() != null) result = joinBranch(expr.keyword(), result, check(expr.defaultBranch()));
        else if (!hasEveryValue(condition, expr.cases().stream().flatMap(matchCase -> matchCase.patterns().stream()).toList())) {
            error(expr.keyword(), "Match expression must be exhaustive. Add a 'default' case.");
        }
        return result == null ? UNKNOWN : result;
    }

    private Type joinBranch(Token keyword, Type result, Type branch) {
        Type joined = join(result, branch);
        if (joined == OBJECT && branch != OBJECT && result != OBJECT) error(keyword, "Incompatible types in match expression branches: " + result + " and " + branch + ".");
        return joined;
    }

    /** Checks arguments against parameters, and fills in the generics that weren't given */
    private void checkArguments(Token token, List<Parameter> parameters, List<Argument> arguments, Map<GenericParameter, Type> generics, String nativeSignature) {
        String prefix = nativeSignature == null ? "" : "Expected " + nativeSignature + ", but ";
        Set<String> names = new HashSet<>();
        for (int i = 0; i < arguments.size(); i++) {
            Argument argument = arguments.get(i);
            Parameter parameter = findParameter(parameters, argument, i);
            String name = argument.isNamed() ? "'" + argument.name().lexeme() + "'" : "number " + (i + 1);
            if (parameter == null || parameter.name() != null && !names.add(parameter.name())) {
                error(token, parameter != null ? "Duplicate argument " + name + "."
                        : prefix.isEmpty() ? "Unexpected argument " + name + "." : prefix + "found unexpected argument " + name + ".");
                check(argument.value());
                continue;
            }
            Token at = argument.isNamed() ? argument.name() : token;
            Type expected = substitute(parameter.type(), generics);
            Type type = argument.value() instanceof CollectionLiteralExpression literal ? checkLiteral(literal, expected) : check(argument.value());
            infer(parameter.type(), type, generics);
            checkFits(type, substitute(parameter.type(), generics), at);
        }
        // once all of them are known, as a later argument can turn T from integer into decimal
        for (int i = 0; i < arguments.size(); i++) {
            Parameter parameter = findParameter(parameters, arguments.get(i), i);
            if (parameter != null) passed.put(arguments.get(i), new Passed(arguments.get(i).isNamed() ? parameters.indexOf(parameter) : i, substitute(parameter.type(), generics)));
        }
        for (int i = 0; i < parameters.size(); i++) {
            Parameter parameter = parameters.get(i);
            if (parameter.isOptional() || (parameter.name() == null ? i < arguments.size() : names.contains(parameter.name()))) continue;
            String name = parameter.name() == null ? "number " + (i + 1) : "'" + parameter.name() + "'";
            error(token, prefix.isEmpty() ? "Missing argument " + name + "." : prefix + "missing argument " + name + ".");
        }
    }

    private static Parameter findParameter(List<Parameter> parameters, Argument argument, int index) {
        if (!argument.isNamed()) return index < parameters.size() ? parameters.get(index) : null;
        return parameters.stream().filter(parameter -> argument.name().lexeme().equals(parameter.name())).findFirst().orElse(null);
    }

    // The names and number of arguments decide which constructors can be called, see TVScriptClass.findBestConstructor
    private static boolean accepts(List<Parameter> parameters, List<Argument> arguments) {
        Set<Parameter> passed = new HashSet<>();
        for (int i = 0; i < arguments.size(); i++) {
            Parameter parameter = findParameter(parameters, arguments.get(i), i);
            if (parameter == null || !passed.add(parameter)) return false;
        }
        return parameters.stream().allMatch(parameter -> parameter.isOptional() || passed.contains(parameter));
    }

    /** The declaration is the FunctionStatement or the binding of a native one, or null if it's implicit */
    public record Constructor(List<Parameter> parameters, Token visibility, Object declaration) {}

    private List<Constructor> constructors(Definition definition) {
        if (definition.statement instanceof TypeStatement type) return List.of(new Constructor(fieldParameters(type.fields(), definition.script, definition), null, null));
        NativeClass nativeClass = nativeClass(definition);
        if (nativeClass != null) {
            return nativeClass.constructors().stream().map(constructor -> new Constructor(nativeFunctionType(constructor.parameters(), null, nativeClass).parameters(), null, constructor)).toList();
        }
        List<FunctionStatement> constructors = ((ClassStatement) definition.statement).constructors();
        if (constructors.isEmpty()) return List.of(new Constructor(List.of(), null, null));
        return constructors.stream().map(constructor -> new Constructor(functionType(constructor, definition.script, generics(definition)).parameters(), constructor.visibility(), constructor)).toList();
    }

    public List<Constructor> fittingConstructors(Definition definition, List<Argument> arguments) {
        List<Constructor> fitting = constructors(definition).stream().filter(constructor -> accepts(constructor.parameters(), arguments)).toList();
        int fewest = fitting.stream().mapToInt(constructor -> constructor.parameters().size()).min().orElse(0);
        return fitting.stream().filter(constructor -> constructor.parameters().size() == fewest).toList();
    }

    private void checkConstructorCall(Token token, Expression call, Definition definition, List<Argument> arguments, Map<GenericParameter, Type> generics) {
        List<Constructor> all = constructors(definition);
        List<Constructor> fitting = fittingConstructors(definition, arguments);
        if (fitting.size() > 1) {
            error(token, "Several constructors of " + definition.name() + " fit these arguments. Name the arguments to choose one.");
        } else if (fitting.isEmpty() && all.size() != 1) {
            error(token, all.isEmpty() ? "Native class '" + definition.name() + "' has no constructors." : "No matching constructor found for " + definition.name() + " with provided arguments.");
        }
        // with a single constructor the arguments are compared to it, for an error that says what's wrong with them
        Constructor constructor = !fitting.isEmpty() ? fitting.getFirst() : all.size() == 1 ? all.getFirst() : null;
        if (constructor == null) {
            arguments.forEach(argument -> check(argument.value()));
            return;
        }
        targets.put(call, constructor);
        checkAccess(new Member(definition, constructor.visibility(), Type.function(NONE), null, null), new Token(TokenType.CONSTRUCTOR, "constructor", null, token.line()));
        checkArguments(token, constructor.parameters(), arguments, generics, null);
    }

    @Override
    public Type visitCallExpression(CallExpression expr) {
        if (expr.callee() instanceof SuperExpression superExpr && superExpr.method().lexeme().equals("constructor")) return checkSuperConstructor(superExpr, expr);
        Type callee = expr.nativeCall() && expr.callee() instanceof VariableExpression variable ? nativeFunction(variable.name()) : check(expr.callee());
        if (!(Type.present(callee) instanceof Function function)) {
            expr.arguments().forEach(argument -> check(argument.value()));
            if (callee instanceof Reference) error(expr.paren(), "Use 'new' to create an object of a class.");
            else if (callee != UNKNOWN) error(expr.paren(), "Can only call functions and classes.");
            return UNKNOWN;
        }
        Map<GenericParameter, Type> generics = unknown(function.generics());
        if (!expr.typeArguments().isEmpty()) setTypeArguments(expr.paren(), calleeName(expr.callee()), context.script, function.generics(), expr.typeArguments(), generics);
        checkArguments(expr.paren(), function.parameters(), expr.arguments(), generics, function.nativeSignature());
        if (expr.typeArguments().isEmpty()) checkInferredBounds(expr.paren(), function.generics(), generics);
        return substitute(function.returnType(), generics);
    }

    private static String calleeName(Expression callee) {
        return callee instanceof VariableExpression variable ? variable.name().lexeme() : callee instanceof GetExpression get ? get.name().lexeme() : "function";
    }

    private void setTypeArguments(Token token, String name, Script script, List<GenericParameter> parameters, List<Token> typeArguments, Map<GenericParameter, Type> generics) {
        List<Type> types = typeArguments.stream().map(this::resolveType).toList();
        checkTypeArguments(token, name, script, parameters, types);
        for (int i = 0; i < parameters.size() && i < types.size(); i++) generics.put(parameters.get(i), types.get(i));
    }

    private void checkInferredBounds(Token token, List<GenericParameter> parameters, Map<GenericParameter, Type> generics) {
        for (GenericParameter parameter : parameters) {
            Generic generic = genericTypes.get(parameter);
            if (generic != null) checkBounds(token, generic, generics.get(parameter));
        }
    }

    private Type checkSuperConstructor(SuperExpression expr, CallExpression call) {
        if (call != context.superCall) error(expr.keyword(), "super(...) can only be the first statement of a constructor.");
        Definition superclass = context.owner == null ? null : superclass(context.owner);
        if (superclass == null) {
            error(expr.keyword(), "There is no superclass to call the constructor of.");
            call.arguments().forEach(argument -> check(argument.value()));
        } else {
            withoutThis(() -> checkConstructorCall(expr.keyword(), call, superclass, call.arguments(), unknown(generics(superclass))));
        }
        return NONE;
    }

    @Override
    public Type visitSuperExpression(SuperExpression expr) {
        String name = expr.method().lexeme();
        if (context.thisType == null) {
            error(expr.keyword(), "Cannot use 'super' outside of a class method.");
            return UNKNOWN;
        }
        Member member;
        if (expr.traitName() != null) {
            Definition trait = find(context.script, expr.traitName().lexeme());
            if (trait == null || !isTrait(trait) || !isSubtype(context.owner, trait)) {
                error(expr.traitName(), "'" + expr.traitName().lexeme() + "' isn't a trait of " + context.owner.name() + ".");
                return UNKNOWN;
            }
            member = findMember(trait, name, false);
        } else {
            member = findInherited(context.owner, name, false);
            long providers = parents(context.owner).stream().map(parent -> findMember(parent.definition(), name, false))
                    .filter(found -> found != null && !found.isAbstract()).map(Member::owner).distinct().count();
            if (providers > 1 && member != null && isTrait(member.owner())) {
                error(expr.method(), "Several traits provide '" + name + "'. Call the one you want with TraitName.super." + name + "().");
            }
        }
        if (member == null || member.isAbstract() || !member.isMethod()) {
            error(expr.method(), "There's no inherited method '" + name + "' to call.");
            return UNKNOWN;
        }
        checkAccess(member, expr.method());
        targets.put(expr, member);
        return member.type();
    }

    @Override
    public Type visitFunctionExpression(FunctionExpression expr) {
        Context inner = new Context(context, List.of());
        inner.returnType = returnType(expr.returnType(), context.script, context.generics);
        Token name = new Token(TokenType.FUNCTION, "function", null, expr.parameters().isEmpty() ? 0 : expr.parameters().getFirst().name().line());
        in(inner, () -> checkBody(name, expr.parameters(), expr.body()));
        return functionType(expr.parameters(), inner.returnType, context.script, context.generics, List.of());
    }

    // The definition a qualified name like network.Client refers to, unless it starts with a variable or class
    private Definition findQualified(Expression object, Token name) {
        String qualifier = AstUtils.flattenQualifiedName(object);
        if (qualifier == null) return null;
        String first = qualifier.contains(".") ? qualifier.substring(0, qualifier.indexOf('.')) : qualifier;
        if (findLocal(first) != null || find(context.script, first) != null) return null;
        Script script = definitions.findScript(context.script, qualifier);
        return script == null ? null : script.definitions.getOrDefault(name.lexeme(), new Definition(script, null));
    }

    @Override
    public Type visitGetExpression(GetExpression expr) {
        Definition definition = findQualified(expr.object(), expr.name());
        if (definition != null) {
            if (definition.statement == null) {
                error(expr.name(), "'" + expr.name().lexeme() + "' is not defined in '" + definition.script.id + "'.");
                return UNKNOWN;
            }
            definitions.checkAccess(context.script, expr.name(), definition);
            targets.put(expr, definition);
            return typeOf(definition, expr.name());
        }
        Set<Object> outerReads = reads; // changes to an object can't be followed
        reads = identitySet();
        Type object = check(expr.object());
        reads = outerReads;
        if (object == UNKNOWN) return UNKNOWN;
        Member member = memberOf(object, expr.object(), expr.name());
        targets.put(expr, member);
        return member == null ? UNKNOWN : memberType(member, object);
    }

    @Override
    public Type visitSetExpression(SetExpression expr) {
        Definition definition = findQualified(expr.object(), expr.name());
        if (definition != null) {
            Type type = visitGetExpression(new GetExpression(expr.object(), expr.name()));
            if (definition.statement != null && !(definition.statement instanceof VarStatement variable && !variable.isConst())) {
                error(expr.name(), "Cannot assign to '" + expr.name().lexeme() + "'.");
            }
            targets.put(expr, definition);
            return check(expr.value(), type, expr.name());
        }
        Type object = check(expr.object());
        Member member = object == UNKNOWN ? null : memberOf(object, expr.object(), expr.name());
        if (member == null) return check(expr.value());
        targets.put(expr, member);
        Type type = check(expr.value(), memberType(member, object), expr.name());
        if (member.isMethod()) error(expr.name(), "'" + expr.name().lexeme() + "' is a method, so it can't be assigned.");
        else if (object instanceof Collection) error(expr.name(), "'" + expr.name().lexeme() + "' can't be assigned.");
        else if (isOwnType(object)) error(expr.name(), "Type fields are immutable.");
        else if (member.field() != null && (member.field().isConst() || isTrait(member.owner()))) checkSetOnce(expr, member);
        return type;
    }

    // A const field without a value is set exactly once, by the constructor of its class
    private void checkSetOnce(SetExpression expr, Member member) {
        String name = "'" + expr.name().lexeme() + "'";
        boolean isSettable = context.constFields != null && context.constFields.stream().anyMatch(field -> field == member.field()) && expr.object() instanceof ThisExpression;
        if (!isSettable) error(expr.name(), "Cannot assign to constant field " + name + ".");
        else if (context.loopDepth > 0) error(expr.name(), "Constant field " + name + " can't be set in a loop, as it can only be set once.");
        else if (!context.assigned.add(member.field())) error(expr.name(), "Constant field " + name + " is already set.");
    }

    @Override
    public Type visitThisExpression(ThisExpression expr) {
        if (context.thisType != null) return context.thisType;
        if (context.constFields != null) {
            error(expr.keyword(), "Cannot use 'this' before the constructor of the superclass is done, as there's no object yet.");
            return UNKNOWN;
        }
        error(expr.keyword(), context.owner != null && context.returnType != null
                ? "Cannot use 'this' in a shared method or operator, as it doesn't belong to an object." : "Cannot use 'this' outside of a class method.");
        return UNKNOWN;
    }

    @Override
    public Type visitNewExpression(NewExpression expr) {
        String name = AstUtils.flattenQualifiedName(expr.callee());
        Definition definition = name == null ? null : find(context.script, name);
        if (definition == null || !isObjectType(definition) || isTrait(definition) || isEnum(definition)) {
            error(expr.keyword(), definition == null ? "Unknown class '" + name + "'." : "'" + name + "' isn't a class, so it can't be created with 'new'.");
            expr.arguments().forEach(argument -> check(argument.value()));
            return UNKNOWN;
        }
        if (name.contains(".")) definitions.checkAccess(context.script, expr.keyword(), definition);
        List<GenericParameter> parameters = generics(definition);
        Map<GenericParameter, Type> generics = unknown(parameters);
        if (!expr.typeArguments().isEmpty()) setTypeArguments(expr.keyword(), name, definition.script, parameters, expr.typeArguments(), generics);
        checkConstructorCall(expr.keyword(), expr, definition, expr.arguments(), generics);
        if (expr.typeArguments().isEmpty()) checkInferredBounds(expr.keyword(), parameters, generics);
        List<Type> arguments = parameters.stream().map(generics::get).toList();
        return new Named(definition, arguments);
    }

    @Override
    public Type visitCollectionLiteralExpression(CollectionLiteralExpression expr) {
        return checkLiteral(expr, UNKNOWN);
    }

    // The elements of a literal are compared to the type it's stored as, so that list[decimal] can be filled with integers
    private Type checkLiteral(CollectionLiteralExpression expr, Type expected) {
        String kind = expr.collectionType().type().name().toLowerCase();
        if (expected instanceof Optional optional) expected = optional.type();
        boolean isKnown = expected instanceof Collection collection && collection.kind().equals(kind) && !collection.elements().contains(UNKNOWN);
        List<Type> elements = isKnown ? ((Collection) expected).elements() : null;
        if (expr.size() != null) check(expr.size(), INTEGER, expr.keyword());
        Type type = literalType(expr, kind, isKnown ? expected : null, elements);
        types.put(expr, type);
        return type;
    }

    private Type literalType(CollectionLiteralExpression expr, String kind, Type expected, List<Type> elements) {
        boolean isKnown = expected != null;
        Type first = null;
        Type last = null;
        for (Expression element : expr.elements()) first = checkElement(expr.keyword(), element, first, isKnown ? elements.getFirst() : null);
        for (MapEntry entry : expr.entries()) {
            first = checkElement(expr.keyword(), entry.key(), first, isKnown ? elements.getFirst() : null);
            last = checkElement(expr.keyword(), entry.value(), last, isKnown ? elements.getLast() : null);
        }
        if (isKnown) return expected;
        if (first == null) first = UNKNOWN;
        return new Collection(kind, kind.equals("map") ? List.of(first, last == null ? UNKNOWN : last) : List.of(first));
    }

    private Type checkElement(Token token, Expression element, Type previous, Type expected) {
        return expected != null ? check(element, expected, token) : join(previous, check(element));
    }

    @Override
    public Type visitIndexExpression(IndexExpression expr) {
        return checkIndex(expr.object(), expr.bracket(), expr.index());
    }

    private Type checkIndex(Expression object, Token bracket, Expression index) {
        Type type = check(object);
        if (type instanceof Collection collection && !collection.kind().equals("set")) {
            if (collection.kind().equals("map")) {
                check(index, collection.elements().getFirst(), bracket);
                return collection.elements().getLast();
            }
            Type indexType = check(index);
            if (indexType == RANGE) return type;
            if (!fits(indexType, INTEGER)) error(bracket, "List index must be an integer, but is " + indexType + ".");
            return collection.elements().getFirst();
        }
        check(index);
        if (type != UNKNOWN) error(bracket, "Only lists and maps can be indexed, but this is " + type + ".");
        return UNKNOWN;
    }

    @Override
    public Type visitIndexSetExpression(IndexSetExpression expr) {
        return check(expr.value(), checkIndex(expr.object(), expr.bracket(), expr.index()), expr.bracket());
    }

    @Override
    public Type visitSliceExpression(SliceExpression expr) {
        Type type = check(expr.object());
        for (Expression bound : new Expression[]{expr.start(), expr.end()}) {
            if (bound != null) check(bound, INTEGER, expr.bracket());
        }
        if (type instanceof Collection collection && collection.kind().equals("list")) return type;
        if (type != UNKNOWN) error(expr.bracket(), "Only lists support slicing.");
        return UNKNOWN;
    }

    @Override
    public Type visitTypeBinaryExpression(TypeBinaryExpression expr) {
        check(expr.left());
        Type type = resolveType(expr.typeName());
        targets.put(expr, type);
        if (expr.operator().type() == TokenType.HAS && type != UNKNOWN && !(type instanceof Named named && isTrait(named.definition()))) {
            error(expr.typeName(), "Expected trait name after 'has'.");
        }
        if (expr.operator().type() == TokenType.IS && type instanceof Generic) {
            error(expr.typeName(), "'is' can't check for " + type + ", because what it stands for isn't known while the script runs.");
        }
        return expr.operator().type() == TokenType.AS ? type : BOOLEAN;
    }
}
