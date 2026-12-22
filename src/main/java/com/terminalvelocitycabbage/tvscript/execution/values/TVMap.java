package com.terminalvelocitycabbage.tvscript.execution.values;

import com.terminalvelocitycabbage.tvscript.errors.RuntimeError;
import com.terminalvelocitycabbage.tvscript.execution.Interpreter;
import com.terminalvelocitycabbage.tvscript.parsing.Token;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class TVMap implements ScriptValue {
    private final Map<Object, Object> values;
    private String keyType;
    private String valueType;

    public TVMap(Map<Object, Object> values) {
        this(values, null, null);
    }

    public TVMap(Map<Object, Object> values, String keyType, String valueType) {
        this.values = values;
        this.keyType = keyType;
        this.valueType = valueType;
    }

    public Map<Object, Object> values() {
        return values;
    }

    public String keyType() {
        return keyType;
    }

    public String valueType() {
        return valueType;
    }

    public void setTypes(String keyType, String valueType) {
        this.keyType = keyType;
        this.valueType = valueType;
    }

    // ---- What compiled scripts call. The compiler already made sure that the types fit

    /** The keys and values as key, value, key, value, ... */
    public static TVMap of(String keyType, String valueType, Object... entries) {
        Map<Object, Object> values = new LinkedHashMap<>();
        for (int i = 0; i < entries.length; i += 2) values.put(entries[i], entries[i + 1]);
        return new TVMap(values, keyType, valueType);
    }

    public long size() {
        return values.size();
    }

    /** map[key], which has to exist */
    public Object at(Object key) {
        Object value = values.get(key);
        if (value == null && !values.containsKey(key)) throw new RuntimeError(null, "Map key not found: " + (key == null ? "none" : key) + ".");
        return value;
    }

    public Object set(Object key, Object value) {
        values.put(key, value);
        return value;
    }

    public Object get(Object key) {
        return values.get(key);
    }

    public void put(Object key, Object value) {
        values.put(key, value);
    }

    public Object remove(Object key) {
        return values.remove(key);
    }

    public void clear() {
        values.clear();
    }

    public boolean containsKey(Object key) {
        return values.containsKey(key);
    }

    public boolean containsValue(Object value) {
        return values.containsValue(value);
    }

    public TVList keyList() {
        return new TVList(new ArrayList<>(values.keySet()), keyType);
    }

    public TVList valueList() {
        return new TVList(new ArrayList<>(values.values()), valueType);
    }

    @Override
    public Object get(Interpreter interpreter, Token name) {
        return switch (name.lexeme()) {
            case "size" -> (long) values.size();
            case "put" -> new CollectionMethod("put", 2) {
                @Override
                protected Object invoke(Interpreter interpreter, List<Object> arguments, Token callToken) {
                    values.put(key(interpreter, arguments.get(0), callToken), value(interpreter, arguments.get(1), callToken));
                    return null;
                }
            };
            case "remove" -> new CollectionMethod("remove", 1) {
                @Override
                protected Object invoke(Interpreter interpreter, List<Object> arguments, Token callToken) {
                    return values.remove(key(interpreter, arguments.get(0), callToken));
                }
            };
            case "clear" -> new CollectionMethod("clear", 0) {
                @Override
                protected Object invoke(Interpreter interpreter, List<Object> arguments, Token callToken) {
                    values.clear();
                    return null;
                }
            };
            case "containsKey" -> new CollectionMethod("containsKey", 1) {
                @Override
                protected Object invoke(Interpreter interpreter, List<Object> arguments, Token callToken) {
                    return values.containsKey(key(interpreter, arguments.get(0), callToken));
                }
            };
            case "containsValue" -> new CollectionMethod("containsValue", 1) {
                @Override
                protected Object invoke(Interpreter interpreter, List<Object> arguments, Token callToken) {
                    return values.containsValue(value(interpreter, arguments.get(0), callToken));
                }
            };
            case "get" -> new CollectionMethod("get", 1) {
                @Override
                protected Object invoke(Interpreter interpreter, List<Object> arguments, Token callToken) {
                    return values.get(key(interpreter, arguments.get(0), callToken));
                }
            };
            case "keys" -> new CollectionMethod("keys", 0) {
                @Override
                protected Object invoke(Interpreter interpreter, List<Object> arguments, Token callToken) {
                    return new TVList(new java.util.ArrayList<>(values.keySet()), keyType);
                }
            };
            case "values" -> new CollectionMethod("values", 0) {
                @Override
                protected Object invoke(Interpreter interpreter, List<Object> arguments, Token callToken) {
                    return new TVList(new java.util.ArrayList<>(values.values()), valueType);
                }
            };
            default -> throw new RuntimeError(name, "Undefined property '" + name.lexeme() + "' on map.");
        };
    }

    @Override
    public Object getAt(Interpreter interpreter, Token bracket, Object index) {
        index = key(interpreter, index, bracket);
        if (!values.containsKey(index)) {
            throw new RuntimeError(bracket, "Map key not found: " + interpreter.stringify(index) + ".");
        }
        return values.get(index);
    }

    @Override
    public void setAt(Interpreter interpreter, Token bracket, Object index, Object value) {
        values.put(key(interpreter, index, bracket), value(interpreter, value, bracket));
    }

    private Object key(Interpreter interpreter, Object key, Token token) {
        return interpreter.toElement(keyType, key, token, "Map expects keys");
    }

    private Object value(Interpreter interpreter, Object value, Token token) {
        return interpreter.toElement(valueType, value, token, "Map expects values");
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof TVMap map && values.equals(map.values);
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
