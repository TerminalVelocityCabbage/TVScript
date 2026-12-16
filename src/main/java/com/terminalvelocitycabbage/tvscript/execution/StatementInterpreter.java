package com.terminalvelocitycabbage.tvscript.execution;

import com.terminalvelocitycabbage.tvscript.ast.Expression;
import com.terminalvelocitycabbage.tvscript.ast.Expression.*;
import com.terminalvelocitycabbage.tvscript.ast.Statement;
import com.terminalvelocitycabbage.tvscript.ast.Statement.*;
import com.terminalvelocitycabbage.tvscript.execution.values.*;
import com.terminalvelocitycabbage.tvscript.parsing.Token;
import com.terminalvelocitycabbage.tvscript.parsing.TokenType;
import com.terminalvelocitycabbage.tvscript.errors.RuntimeError;
import com.terminalvelocitycabbage.tvscript.util.AstUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class StatementInterpreter implements Statement.Visitor<Void> {

    private final Interpreter interpreter;

    public StatementInterpreter(Interpreter interpreter) {
        this.interpreter = interpreter;
    }

    @Override
    public Void visitExpressionStatement(ExpressionStatement stmt) {
        interpreter.evaluate(stmt.expression());
        return null;
    }

    @Override
    public Void visitBlockStatement(BlockStatement stmt) {
        interpreter.executeBlock(stmt.statements(), new Environment(interpreter.environment));
        return null;
    }

    @Override
    public Void visitIfStatement(IfStatement stmt) {
        // if value is Type -> alias: and if value ? alias:
        if (stmt.condition() instanceof TypeBinaryExpression test && test.alias() != null) {
            Object value = interpreter.evaluate(test.left());
            executeWithAlias(stmt, test.alias(), value, interpreter.isInstance(value, test.typeName()));
            return null;
        }
        if (stmt.condition() instanceof PresentExpression test && test.alias() != null) {
            Object value = interpreter.evaluate(test.value());
            executeWithAlias(stmt, test.alias(), value, value != null);
            return null;
        }

        if (interpreter.isTruthy(stmt.keyword(), interpreter.evaluate(stmt.condition()))) {
            interpreter.execute(stmt.thenBranch());
        } else if (stmt.elseBranch() != null) {
            interpreter.execute(stmt.elseBranch());
        }
        return null;
    }

    private void executeWithAlias(IfStatement stmt, Token alias, Object value, boolean matches) {
        if (!matches) {
            interpreter.execute(stmt.elseBranch());
            return;
        }
        Environment scope = new Environment(interpreter.environment);
        scope.define(alias, value, TokenType.VAR, true);
        interpreter.executeBlock(List.of(stmt.thenBranch()), scope);
    }

    @Override
    public Void visitWhileStatement(WhileStatement stmt) {
        while (interpreter.isTruthy(stmt.keyword(), interpreter.evaluate(stmt.condition()))) {
            try {
                interpreter.execute(stmt.body());
            } catch (Interpreter.BreakException e) {
                break;
            } catch (Interpreter.ContinueException e) {
                // continue
            }
        }
        return null;
    }
    @Override
    public Void visitForStatement(ForStatement stmt) {
        Object iterableObj = interpreter.evaluate(stmt.range());

        Environment previous = interpreter.environment;
        try {
            if (iterableObj instanceof RangeValue range) {
                if (stmt.valueName() != null) {
                    throw new RuntimeError(stmt.keyword(), "Range iteration supports only a single loop variable.");
                }
                interpreter.executeRangeLoop(stmt, previous, range);
            } else if (iterableObj instanceof TVList list) {
                if (stmt.valueName() != null) {
                    throw new RuntimeError(stmt.keyword(), "List iteration supports only a single loop variable.");
                }
                interpreter.executeValueLoop(stmt, previous, list.values());
            } else if (iterableObj instanceof TVSet set) {
                if (stmt.valueName() != null) {
                    throw new RuntimeError(stmt.keyword(), "Set iteration supports only a single loop variable.");
                }
                interpreter.executeValueLoop(stmt, previous, set.values());
            } else if (iterableObj instanceof TVMap map) {
                interpreter.executeMapLoop(stmt, previous, map.values());
            } else {
                throw new RuntimeError(stmt.keyword(), "Expected range, list, set, or map in for loop.");
            }
        } catch (Interpreter.BreakException e) {
            // break
        } finally {
            interpreter.environment = previous;
        }
        return null;
    }
    @Override
    public Void visitMatchStatement(MatchStatement stmt) {
        Object condition = interpreter.evaluate(stmt.condition());

        for (MatchStatement.Case matchCase : stmt.cases()) {
            for (Expression pattern : matchCase.patterns()) {
                Object patternValue = interpreter.evaluate(pattern);
                if (interpreter.matchPattern(condition, patternValue)) {
                    interpreter.execute(matchCase.branch());
                    return null;
                }
            }
        }

        // only an enum can be matched without a default, and it can be none
        if (stmt.defaultBranch() == null) throw new RuntimeError(stmt.keyword(), "No case matches " + interpreter.stringify(condition) + ".");
        interpreter.execute(stmt.defaultBranch());
        return null;
    }
    @Override
    public Void visitFunctionStatement(FunctionStatement stmt) {
        TVScriptFunction function = new TVScriptFunction(stmt, interpreter.environment);
        interpreter.environment.define(stmt.name(), function, TokenType.FUNCTION, true);

        return null;
    }
    // What the methods of a class, type or trait close over. Holds the declaring one as "class" once it exists, which decides what
    // super and private members refer to. Being a keyword, scripts can't use the name themselves
    private Environment memberScope() {
        return new Environment(interpreter.environment);
    }

    @Override
    public Void visitClassStatement(ClassStatement stmt) {
        NativeClass nativeClassBinding = null;
        if (stmt.isNative()) {
            nativeClassBinding = interpreter.environment.getNativeClass(stmt.name().lexeme());
            if (nativeClassBinding == null) {
                throw new RuntimeError(stmt.name(), "Native class binding for '" + stmt.name().lexeme() + "' not found.");
            }
        }

        TVScriptClass superclass = null;
        if (stmt.superclass() != null) {
            Object obj = interpreter.findType(stmt.superclass().lexeme());
            if (!(obj instanceof TVScriptClass)) {
                throw new RuntimeError(stmt.superclass(), "Superclass must be a class.");
            }
            superclass = (TVScriptClass) obj;
        }

        List<TVScriptTrait> traits = new ArrayList<>();
        for (Token traitToken : stmt.traits()) {
            Object obj = interpreter.findType(traitToken.lexeme());
            if (!(obj instanceof TVScriptTrait)) {
                throw new RuntimeError(traitToken, "Only traits can be implemented.");
            }
            traits.add((TVScriptTrait) obj);
        }

        Environment classScope = memberScope();
        Map<String, TVScriptFunction> methods = new HashMap<>();
        for (FunctionStatement method : stmt.methods()) {
            methods.put(method.name().lexeme(), new TVScriptFunction(method, classScope));
        }

        Map<String, TVScriptFunction> staticMethods = new HashMap<>();
        for (FunctionStatement method : stmt.staticMethods()) {
            staticMethods.put(method.name().lexeme(), new TVScriptFunction(method, classScope));
        }

        List<TVScriptFunction> constructors = new ArrayList<>();
        if (!stmt.isNative()) {
            for (FunctionStatement constructorStmt : stmt.constructors()) {
                constructors.add(new TVScriptFunction(constructorStmt, classScope));
            }
        }

        TVScriptClass klass = new TVScriptClass(
                stmt.name().lexeme(),
                superclass,
                traits,
                stmt.fields(),
                methods,
                staticMethods,
                constructors,
                new HashMap<>(),
                false,
                nativeClassBinding
        );
        klass.scope = classScope;
        classScope.define("class", klass, TokenType.CLASS, true);
        interpreter.environment.define(stmt.name(), klass, TokenType.CLASS, true);

        return null;
    }
    @Override
    public Void visitTraitStatement(TraitStatement stmt) {
        List<TVScriptTrait> traits = new ArrayList<>();
        for (Token traitToken : stmt.traits()) {
            Object obj = interpreter.findType(traitToken.lexeme());
            if (!(obj instanceof TVScriptTrait)) {
                throw new RuntimeError(traitToken, "Only traits can be extended by other traits.");
            }
            traits.add((TVScriptTrait) obj);
        }

        Environment traitScope = memberScope();
        Map<String, TVScriptFunction> traitMethods = new HashMap<>();
        for (FunctionStatement method : stmt.methods()) {
            TVScriptFunction function = new TVScriptFunction(method, traitScope);
            traitMethods.put(method.name().lexeme(), function);
        }

        Map<String, Object> constantFields = new HashMap<>();
        for (VarStatement field : stmt.fields()) {
            Object value = null;
            if (field.initializer() != null) {
                value = interpreter.evaluate(field.initializer());
            }
            constantFields.put(field.name().lexeme(), value);
        }

        TVScriptTrait trait = new TVScriptTrait(stmt.name().lexeme(), traits, stmt.fields(), traitMethods, constantFields);
        traitScope.define("class", trait, TokenType.TRAIT, true);
        interpreter.environment.define(stmt.name(), trait, TokenType.TRAIT, true);
        return null;
    }
    @Override
    public Void visitTypeStatement(TypeStatement stmt) {
        List<TVScriptTrait> traits = new ArrayList<>();
        for (Token traitToken : stmt.traits()) {
            Object obj = interpreter.findType(traitToken.lexeme());
            if (!(obj instanceof TVScriptTrait)) {
                throw new RuntimeError(traitToken, "Only traits can be implemented.");
            }
            traits.add((TVScriptTrait) obj);
        }

        Environment typeScope = memberScope();
        Map<String, TVScriptFunction> methods = new HashMap<>();
        for (FunctionStatement method : stmt.methods()) {
            TVScriptFunction function = new TVScriptFunction(method, typeScope);
            methods.put(method.name().lexeme(), function);
        }

        Map<String, List<TVScriptFunction>> operators = new HashMap<>();
        for (FunctionStatement operator : stmt.operators()) {
            TVScriptFunction function = new TVScriptFunction(operator, typeScope);
            operators.computeIfAbsent(operator.name().lexeme(), k -> new ArrayList<>()).add(function);
        }

        TVScriptClass type = new TVScriptClass(
                stmt.name().lexeme(),
                null,
                traits,
                stmt.fields(),
                methods,
                new HashMap<>(),
                new ArrayList<>(),
                operators,
                true,
                null
        );
        type.scope = typeScope;
        typeScope.define("class", type, TokenType.CLASS, true);
        interpreter.environment.define(stmt.name(), type, TokenType.CLASS, true);
        return null;
    }
    @Override public Void visitConstraintStatement(ConstraintStatement stmt) { return null; }
    @Override
    public Void visitEnumStatement(EnumStatement stmt) {
        EnumType type = new EnumType(stmt.name().lexeme(), new LinkedHashMap<>());
        interpreter.environment.define(stmt.name(), type, TokenType.ENUM, true);
        List<String> fieldNames = stmt.fields().stream().map(field -> field.name().lexeme()).toList();
        for (EnumStatement.Value value : stmt.values()) {
            Map<String, Object> arguments = AstUtils.nameArguments(interpreter.evaluateArguments(value.arguments()), fieldNames);
            Map<String, Object> fields = new HashMap<>();
            for (VarStatement field : stmt.fields()) {
                String name = field.name().lexeme();
                fields.put(name, arguments.containsKey(name) ? interpreter.convert(field.type(), arguments.get(name), value.name(), interpreter.environment)
                        : interpreter.initialValue(field, interpreter.environment));
            }
            type.values().put(value.name().lexeme(), new EnumValue(type, value.name().lexeme(), fields));
        }
        return null;
    }
    @Override
    public Void visitEventStatement(EventStatement stmt) {
        String key = AstUtils.eventKey(stmt.name().lexeme());
        String scriptId = interpreter.environment.script().id;
        String fullName = scriptId.equals("default") ? stmt.name().lexeme() : scriptId + "." + stmt.name().lexeme();
        interpreter.environment.define(key, new EventDefinition(fullName, stmt, interpreter.environment), TokenType.EVENT, true);
        return null;
    }
    @Override
    public Void visitOnStatement(OnStatement stmt) {
        if (stmt.eventName().lexeme().equals("InitializedEvent")) {
            // runs once, when this script finishes loading (Interpreter.interpret): on the event bus every later script would run it again
            Environment closure = interpreter.environment;
            interpreter.initializers.add(() -> interpreter.executeBlock(List.of(stmt.body()), new Environment(closure)));
            return null;
        }
        interpreter.eventSystem.registerListener(interpreter.findEvent(stmt.eventName()), stmt, interpreter, interpreter.environment);
        return null;
    }
    @Override
    public Void visitDispatchStatement(DispatchStatement stmt) {
        EventDefinition event = interpreter.findEvent(stmt.eventName());
        List<VarStatement> fields = event.statement().fields();
        Map<String, Object> values = AstUtils.nameArguments(interpreter.evaluateArguments(stmt.arguments()), fields.stream().map(field -> field.name().lexeme()).toList());
        for (VarStatement field : fields) {
            if (!values.containsKey(field.name().lexeme())) values.put(field.name().lexeme(), interpreter.initialValue(field, event.scope()));
        }
        values.replaceAll((name, value) -> interpreter.toNativeValue(value));
        interpreter.eventSystem.dispatch(event, values);
        return null;
    }
    @Override
    public Void visitReturnStatement(ReturnStatement stmt) {
        Object value = null;
        if (stmt.value() != null) value = interpreter.evaluate(stmt.value());
        throw new TVScriptFunction.Return(value);
    }
    @Override
    public Void visitBreakStatement(BreakStatement stmt) {
        throw new Interpreter.BreakException();
    }
    @Override
    public Void visitContinueStatement(ContinueStatement stmt) {
        throw new Interpreter.ContinueException();
    }
    @Override
    public Void visitPrintStatement(PrintStatement stmt) {
        Object value = interpreter.evaluate(stmt.expression());
        System.out.println(interpreter.stringify(value));
        return null;
    }
    @Override
    public Void visitVarStatement(VarStatement stmt) {
        Object value = interpreter.initialValue(stmt, interpreter.environment);

        // an inferred decimal still turns integers into decimals. Nothing else depends on the type here, as the checker knows it
        TokenType type = value instanceof Double && stmt.type().type() != TokenType.TYPE_DECIMAL ? TokenType.TYPE_DECIMAL : stmt.type().type();
        interpreter.environment.define(stmt.name(), value, type, stmt.isConst());
        return null;
    }
    @Override
    public Void visitImportStatement(ImportStatement stmt) {
        return null; // see Interpreter.declare
    }
    @Override
    public Void visitPassStatement(PassStatement stmt) {
        return null;
    }
}
