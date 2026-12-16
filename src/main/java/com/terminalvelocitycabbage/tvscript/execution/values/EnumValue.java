package com.terminalvelocitycabbage.tvscript.execution.values;

import com.terminalvelocitycabbage.tvscript.execution.Interpreter;
import com.terminalvelocitycabbage.tvscript.parsing.Token;

import java.util.Map;

/** One of the values of an enum. Not a record, as there is only one of each and it only equals itself */
public final class EnumValue implements ScriptValue {

    private final EnumType type;
    private final String name;
    private final Map<String, Object> fields;

    public EnumValue(EnumType type, String name, Map<String, Object> fields) {
        this.type = type;
        this.name = name;
        this.fields = fields;
    }

    public EnumType type() {
        return type;
    }

    @Override
    public Object get(Interpreter interpreter, Token name) {
        return fields.containsKey(name.lexeme()) ? fields.get(name.lexeme()) : ScriptValue.super.get(interpreter, name);
    }

    @Override
    public String toString() {
        return name;
    }
}
