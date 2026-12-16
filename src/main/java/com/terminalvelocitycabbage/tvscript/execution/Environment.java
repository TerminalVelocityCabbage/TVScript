package com.terminalvelocitycabbage.tvscript.execution;

import com.terminalvelocitycabbage.tvscript.errors.RuntimeError;
import com.terminalvelocitycabbage.tvscript.parsing.Token;
import com.terminalvelocitycabbage.tvscript.parsing.TokenType;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Manages variable bindings and scopes during execution.
 */
public class Environment {

    private final Environment enclosing;
    private final Map<String, VariableInfo> values = new HashMap<>();
    private final Map<String, TVScriptNativeFunction> nativeFunctions = new HashMap<>();
    private final Map<String, NativeClass> nativeClasses = new HashMap<>();

    /**
     * Information about a variable.
     */
    public static class VariableInfo {
        public Object value;
        public final TokenType type;
        public final boolean isConst;

        public VariableInfo(Object value, TokenType type, boolean isConst) {
            this.value = value;
            this.type = type;
            this.isConst = isConst;
        }
    }

    /**
     * Creates a new global environment.
     */
    public Environment() {
        this.enclosing = null;
    }

    /**
     * Creates a new environment nested within the given enclosing environment.
     * @param enclosing The enclosing environment.
     */
    public Environment(Environment enclosing) {
        this.enclosing = enclosing;
    }

    public Environment getEnclosing() {
        return enclosing;
    }

    /** The script this is a part of, or null for what's shared by all scripts */
    ScriptEnvironment script() {
        return enclosing == null ? null : enclosing.script();
    }

    public void defineNative(TVScriptNativeFunction function) {
        nativeFunctions.put(function.name(), function);
    }

    public TVScriptNativeFunction getNativeFunction(String name) {
        TVScriptNativeFunction function = nativeFunctions.get(name);
        return function != null || enclosing == null ? function : enclosing.getNativeFunction(name);
    }

    public Collection<TVScriptNativeFunction> getNativeFunctions() {
        Map<String, TVScriptNativeFunction> result = new HashMap<>();
        if (enclosing != null) {
            for (TVScriptNativeFunction function : enclosing.getNativeFunctions()) {
                result.put(function.name(), function);
            }
        }
        result.putAll(nativeFunctions);
        return result.values();
    }

    public void defineNativeClass(NativeClass nativeClass) {
        nativeClasses.put(nativeClass.scriptName(), nativeClass);
    }

    public boolean hasNativeClass(String name) {
        if (nativeClasses.containsKey(name)) {
            return true;
        }
        return enclosing != null && enclosing.hasNativeClass(name);
    }

    public NativeClass getNativeClass(String name) {
        if (nativeClasses.containsKey(name)) {
            return nativeClasses.get(name);
        }
        if (enclosing != null) {
            return enclosing.getNativeClass(name);
        }
        return null;
    }

    public Collection<NativeClass> getNativeClasses() {
        Map<String, NativeClass> result = new LinkedHashMap<>();
        if (enclosing != null) {
            for (NativeClass nativeClass : enclosing.getNativeClasses()) {
                result.put(nativeClass.scriptName(), nativeClass);
            }
        }
        result.putAll(nativeClasses);
        return result.values();
    }

    public void define(String name, Object value, TokenType type, boolean isConst) {
        define(name, new VariableInfo(castIfNeeded(type, value), type, isConst));
    }

    void define(String name, VariableInfo info) {
        values.put(name, info);
    }

    /** Defines a variable in this scope. The type checker makes sure that a function doesn't define a name twice */
    public void define(Token name, Object value, TokenType type, boolean isConst) {
        value = castIfNeeded(type, value);
        checkType(name, type, value);
        define(name.lexeme(), new VariableInfo(value, type, isConst));
    }

    /** What a name refers to here, or null. It can include the script that defines it */
    VariableInfo find(String name) {
        VariableInfo info = values.get(name);
        return info != null || enclosing == null ? info : enclosing.find(name);
    }

    /** The value of a variable, or null if there is none */
    public Object get(String name) {
        VariableInfo info = find(name);
        return info == null ? null : info.value;
    }

    public Object get(Token name) {
        return getInfo(name).value;
    }

    public VariableInfo getInfo(Token name) {
        VariableInfo info = find(name.lexeme());
        if (info == null) throw new RuntimeError(name, "Undefined variable '" + name.lexeme() + "'.");
        return info;
    }

    public void assign(Token name, Object value) {
        assign(getInfo(name), name, value);
    }

    static void assign(VariableInfo info, Token name, Object value) {
        if (info.isConst) throw new RuntimeError(name, "Cannot assign to constant variable '" + name.lexeme() + "'.");
        value = castIfNeeded(info.type, value);
        checkType(name, info.type, value);
        info.value = value;
    }

    private static Object castIfNeeded(TokenType type, Object value) {
        if (type == TokenType.TYPE_DECIMAL && value instanceof Long) {
            return (double) (long) value;
        }
        return value;
    }

    private static void checkType(Token name, TokenType type, Object value) {
        if (value == null) return; // none is allowed for all types?
        
        switch (type) {
            case TYPE_INTEGER:
                if (!(value instanceof Long)) {
                    throw new RuntimeError(name, "Expected integer value but got " + value.getClass().getSimpleName() + ".");
                }
                break;
            case TYPE_DECIMAL:
                if (!(value instanceof Double || value instanceof Long)) {
                    throw new RuntimeError(name, "Expected decimal value but got " + value.getClass().getSimpleName() + ".");
                }
                break;
            case TYPE_STRING:
                if (!(value instanceof String)) {
                    throw new RuntimeError(name, "Expected string value but got " + value.getClass().getSimpleName() + ".");
                }
                break;
            case TYPE_BOOLEAN:
                if (!(value instanceof Boolean)) {
                    throw new RuntimeError(name, "Expected boolean value but got " + value.getClass().getSimpleName() + ".");
                }
                break;
            default:
                break;
        }
    }

    public static class GlobalBuilder {
        private final Environment global = new Environment();
        private final Map<String, NativeClass> nativeClassDefinitions = new LinkedHashMap<>();

        public GlobalBuilder withNativeFunction(TVScriptNativeFunction function) {
            global.defineNative(function);
            return this;
        }

        public GlobalBuilder withNativeFunctions(Collection<TVScriptNativeFunction> functions) {
            for (TVScriptNativeFunction function : functions) {
                withNativeFunction(function);
            }
            return this;
        }

        public GlobalBuilder withClass(NativeClass nativeClass) {
            NativeClass previous = nativeClassDefinitions.putIfAbsent(nativeClass.scriptName(), nativeClass);
            if (previous != null) {
                throw new IllegalStateException("Duplicate native class registration for '"
                        + nativeClass.scriptName() + "': "
                        + previous.javaClass().getSimpleName() + " and "
                        + nativeClass.javaClass().getSimpleName() + ".");
            }
            return this;
        }

        public Environment build() {
            for (NativeClass nativeClass : nativeClassDefinitions.values()) {
                nativeClass.resolveReferences(nativeClassDefinitions);
            }
            for (NativeClass nativeClass : nativeClassDefinitions.values()) {
                global.defineNativeClass(nativeClass);
            }
            return global;
        }
    }
}
