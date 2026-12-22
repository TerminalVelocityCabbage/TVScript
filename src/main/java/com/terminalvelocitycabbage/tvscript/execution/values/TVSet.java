package com.terminalvelocitycabbage.tvscript.execution.values;

import com.terminalvelocitycabbage.tvscript.errors.RuntimeError;
import com.terminalvelocitycabbage.tvscript.execution.Interpreter;
import com.terminalvelocitycabbage.tvscript.parsing.Token;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public class TVSet implements ScriptValue {
    private final Set<Object> values;
    private String elementType;

    public TVSet(Set<Object> values) {
        this(values, null);
    }

    public TVSet(Set<Object> values, String elementType) {
        this.values = values;
        this.elementType = elementType;
    }

    public Set<Object> values() {
        return values;
    }

    public String elementType() {
        return elementType;
    }

    public void setElementType(String elementType) {
        this.elementType = elementType;
    }

    // ---- What compiled scripts call. The compiler already made sure that the types fit

    public static TVSet of(String elementType, Object... values) {
        return new TVSet(new LinkedHashSet<>(Arrays.asList(values)), elementType);
    }

    public long size() {
        return values.size();
    }

    public void add(Object value) {
        values.add(value);
    }

    public boolean remove(Object value) {
        return values.remove(value);
    }

    public void clear() {
        values.clear();
    }

    public boolean contains(Object value) {
        return values.contains(value);
    }

    @Override
    public Object get(Interpreter interpreter, Token name) {
        return switch (name.lexeme()) {
            case "size" -> (long) values.size();
            case "add" -> new CollectionMethod("add", 1) {
                @Override
                protected Object invoke(Interpreter interpreter, List<Object> arguments, Token callToken) {
                    values.add(element(interpreter, arguments.get(0), callToken));
                    return null;
                }
            };
            case "remove" -> new CollectionMethod("remove", 1) {
                @Override
                protected Object invoke(Interpreter interpreter, List<Object> arguments, Token callToken) {
                    return values.remove(element(interpreter, arguments.get(0), callToken));
                }
            };
            case "clear" -> new CollectionMethod("clear", 0) {
                @Override
                protected Object invoke(Interpreter interpreter, List<Object> arguments, Token callToken) {
                    values.clear();
                    return null;
                }
            };
            case "contains" -> new CollectionMethod("contains", 1) {
                @Override
                protected Object invoke(Interpreter interpreter, List<Object> arguments, Token callToken) {
                    return values.contains(element(interpreter, arguments.get(0), callToken));
                }
            };
            default -> throw new RuntimeError(name, "Undefined property '" + name.lexeme() + "' on set.");
        };
    }

    private Object element(Interpreter interpreter, Object value, Token token) {
        return interpreter.toElement(elementType, value, token, "Set expects elements");
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof TVSet set && values.equals(set.values);
    }

    @Override
    public int hashCode() {
        return values.hashCode();
    }

    @Override
    public String toString() {
        return values.toString();
    }
}
