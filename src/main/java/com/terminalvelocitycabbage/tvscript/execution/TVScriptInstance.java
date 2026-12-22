package com.terminalvelocitycabbage.tvscript.execution;

import com.terminalvelocitycabbage.tvscript.errors.RuntimeError;
import com.terminalvelocitycabbage.tvscript.parsing.Token;

import com.terminalvelocitycabbage.tvscript.execution.values.ScriptValue;

import java.util.HashMap;
import java.util.Map;

public class TVScriptInstance implements ScriptValue {
    private final TVScriptClass klass;
    private final Interpreter interpreter;
    private final Object nativeObject;
    private final Map<String, Object> fields = new HashMap<>();

    public TVScriptInstance(TVScriptClass klass) {
        this(klass, null, null);
    }

    public TVScriptInstance(TVScriptClass klass, Interpreter interpreter, Object nativeObject) {
        this.klass = klass;
        this.interpreter = interpreter;
        this.nativeObject = nativeObject;
    }

    public TVScriptClass getType() {
        return klass;
    }

    public Object getNativeObject() {
        return nativeObject;
    }

    @Override
    public Object get(Interpreter interpreter, Token name) {
        if (fields.containsKey(name.lexeme())) {
            return fields.get(name.lexeme());
        }

        TVScriptFunction method = klass.findMethod(name.lexeme());
        if (method != null) {
            return method.bind(this);
        }

        Object nativeMember = klass.getNativeInstanceMember(this, name, interpreter);
        if (nativeMember != TVScriptClass.MISSING_MEMBER) {
            return nativeMember;
        }

        throw new RuntimeError(name, "Undefined property '" + name.lexeme() + "'.");
    }

    public Object get(Token name) {
        return get(this.interpreter, name);
    }

    public void defineField(Token name, Object value) {
        fields.put(name.lexeme(), value);
    }

    @Override
    public void set(Interpreter interpreter, Token name, Object value) {
        if (klass.setNativeInstanceProperty(this, name, value, interpreter)) {
            return;
        }

        if (klass.isType && fields.containsKey(name.lexeme())) {
            throw new RuntimeError(name, "Type fields are immutable.");
        }
        fields.put(name.lexeme(), klass.convertField(interpreter, name, value));
    }

    public void set(Token name, Object value) {
        set(this.interpreter, name, value);
    }

    private Object callMethod(TVScriptFunction method, Map<String, Object> arguments) {
        return method.bind(this).call(interpreter, arguments, null);
    }

    // Values of a type are equal when their fields are, objects only when their class says so
    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (other == null) return false;
        TVScriptFunction method = klass.findMethod("equals");
        if (method != null) return (boolean) callMethod(method, Map.of("$0", other));
        if (nativeObject != null) return other instanceof TVScriptInstance instance && nativeObject.equals(instance.nativeObject);
        return klass.isType && other instanceof TVScriptInstance instance && instance.klass == klass && fields.equals(instance.fields);
    }

    @Override
    public int hashCode() {
        TVScriptFunction method = klass.findMethod("hashCode");
        if (method != null) return Long.hashCode((long) callMethod(method, Map.of()));
        if (nativeObject != null) return nativeObject.hashCode();
        return klass.isType ? fields.hashCode() : System.identityHashCode(this);
    }

    @Override
    public String toString() {
        TVScriptFunction method = klass.findMethod("toString");
        if (method != null) return (String) callMethod(method, Map.of());
        return nativeObject != null ? nativeObject.toString() : klass.name + " instance";
    }
}
