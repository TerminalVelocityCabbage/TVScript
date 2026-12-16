package com.terminalvelocitycabbage.tvscript.execution;

import com.terminalvelocitycabbage.tvscript.ast.Expression;
import com.terminalvelocitycabbage.tvscript.ast.Statement;
import com.terminalvelocitycabbage.tvscript.errors.RuntimeError;
import com.terminalvelocitycabbage.tvscript.parsing.Token;
import com.terminalvelocitycabbage.tvscript.parsing.TokenType;
import com.terminalvelocitycabbage.tvscript.ast.Statement.FunctionStatement;
import com.terminalvelocitycabbage.tvscript.ast.Statement.FunctionStatement.Parameter;
import com.terminalvelocitycabbage.tvscript.util.AstUtils;

import java.util.List;
import java.util.Map;

/**
 * Represents a user-defined function or closure in TVScript.
 */
public class TVScriptFunction implements TVScriptCallable {

    private final String name;
    private final List<Parameter> parameters;
    private final Statement body;
    private final Environment closure;
    private final Token returnType;
    private final boolean isOverride;
    private final boolean isDefault;

    public TVScriptFunction(String name, List<Parameter> parameters, Statement body, Environment closure, Token returnType, boolean isOverride, boolean isDefault) {
        this.name = name;
        this.parameters = parameters;
        this.body = body;
        this.closure = closure;
        this.returnType = returnType;
        this.isOverride = isOverride;
        this.isDefault = isDefault;
    }

    public TVScriptFunction(Expression.FunctionExpression declaration, Environment closure) {
        this(null, declaration.parameters(), declaration.body(), closure, declaration.returnType(), false, false);
    }

    public TVScriptFunction(FunctionStatement declaration, Environment closure) {
        this(declaration.name() != null ? declaration.name().lexeme() : null, declaration.parameters(), declaration.body(), closure, declaration.returnType(), declaration.isOverride(), declaration.isDefault());
    }

    public TVScriptFunction bind(TVScriptInstance instance) {
        Environment environment = new Environment(closure);
        // define "this" in the closure
        // We use a dummy token for 'this'
        environment.define(new Token(TokenType.THIS, "this", null, 0), instance, TokenType.NONE, true);
        return new TVScriptFunction(name, parameters, body, environment, returnType, isOverride, isDefault);
    }

    public List<Parameter> parameters() {
        return parameters;
    }

    List<String> parameterNames() {
        return parameters.stream().map(parameter -> parameter.name().lexeme()).toList();
    }

    /** Whether a function type fits this. What it returns can be ignored, so -> none always fits */
    boolean matches(String functionType) {
        int end = AstUtils.parametersEnd(functionType);
        List<String> own = parameters.stream().map(parameter -> parameter.type().lexeme() + " " + parameter.name().lexeme()).toList();
        String expected = functionType.substring(end + 5);
        return own.equals(AstUtils.splitTopLevel(functionType.substring(1, end), ','))
                && (expected.equals("none") || returnType != null && returnType.lexeme().equals(expected));
    }

    @Override
    public int arity() {
        return parameters.size();
    }

    @Override
    public Object call(Interpreter interpreter, Map<String, Object> arguments, Token callToken) {
        Environment environment = new Environment(closure);

        Map<String, Object> finalArgs = AstUtils.nameArguments(arguments, parameterNames());

        // Check for unexpected arguments
        for (String argName : finalArgs.keySet()) {
            boolean found = false;
            for (Parameter parameter : parameters) {
                if (parameter.name().lexeme().equals(argName)) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                throw new RuntimeError(callToken, "Unexpected argument " + AstUtils.describeArgument(argName) + ".");
            }
        }

        for (int i = 0; i < parameters.size(); i++) {
            Parameter parameter = parameters.get(i);
            String paramName = parameter.name().lexeme();
            Object value = finalArgs.get(paramName);

            // Handle default value if argument not provided
            if (value == null && !finalArgs.containsKey(paramName)) {
                if (parameter.defaultValue() != null) {
                    value = interpreter.evaluate(parameter.defaultValue(), environment);
                } else {
                    // This should ideally be caught earlier, but let's be safe
                    throw new RuntimeError(parameter.name(), "Missing argument '" + paramName + "'.");
                }
            }

            environment.define(parameter.name(), interpreter.convert(parameter.type(), value, parameter.name(), closure), parameter.type().type(), false);
        }

        try {
            interpreter.executeBlock(((Statement.BlockStatement) body).statements(), environment);
        } catch (Return returnValue) {
            return returnType == null ? returnValue.value : interpreter.convert(returnType, returnValue.value, callToken, closure);
        }

        return null;
    }

    @Override
    public String toString() {
        if (name == null) return "<function>";
        return "<function " + name + ">";
    }

    /**
     * Exception used to unwind the stack when a return statement is executed.
     */
    public static class Return extends RuntimeException {
        public final Object value;
        public Return(Object value) {
            super(null, null, false, false);
            this.value = value;
        }
    }

    // super(...) has to be the first statement of a constructor, see TypeChecker
    boolean callsSuperConstructor() {
        return AstUtils.superConstructorCall(body) != null;
    }

    boolean hasBody() {
        return body != null;
    }

    public boolean isDefault() {
        return isDefault;
    }

    public boolean isOverride() {
        return isOverride;
    }
}
