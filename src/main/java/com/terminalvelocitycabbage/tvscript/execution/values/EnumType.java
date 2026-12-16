package com.terminalvelocitycabbage.tvscript.execution.values;

import com.terminalvelocitycabbage.tvscript.errors.RuntimeError;
import com.terminalvelocitycabbage.tvscript.execution.Interpreter;
import com.terminalvelocitycabbage.tvscript.parsing.Token;

import java.util.Map;

/** An enum itself, as in HorizontalLayout.LEFT. Its values are in the order they're defined */
public record EnumType(String name, Map<String, EnumValue> values) implements ScriptValue {

    @Override
    public Object get(Interpreter interpreter, Token name) {
        EnumValue value = values.get(name.lexeme());
        if (value == null) throw new RuntimeError(name, "Undefined " + this.name + " '" + name.lexeme() + "'.");
        return value;
    }

    @Override
    public String toString() {
        return name;
    }
}
