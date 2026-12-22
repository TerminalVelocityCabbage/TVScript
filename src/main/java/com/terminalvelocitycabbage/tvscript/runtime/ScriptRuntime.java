package com.terminalvelocitycabbage.tvscript.runtime;

import com.terminalvelocitycabbage.tvevents.Event;
import com.terminalvelocitycabbage.tvevents.EventBus;
import com.terminalvelocitycabbage.tvscript.errors.RuntimeError;
import com.terminalvelocitycabbage.tvscript.execution.Environment;
import com.terminalvelocitycabbage.tvscript.execution.NativeClass;
import com.terminalvelocitycabbage.tvscript.execution.TVScriptNativeFunction;
import com.terminalvelocitycabbage.tvscript.execution.values.RangeValue;
import com.terminalvelocitycabbage.tvscript.execution.values.TVList;
import com.terminalvelocitycabbage.tvscript.execution.values.TVMap;
import com.terminalvelocitycabbage.tvscript.execution.values.TVSet;

import java.lang.reflect.InvocationTargetException;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * What compiled scripts call for everything that isn't a single operation in Java. Behaves like the interpreter does.
 */
public final class ScriptRuntime {

    private static Environment globals = new Environment();

    private ScriptRuntime() {}

    /** Sets the native classes and functions of compiled scripts. They have to be the ones the scripts were compiled with */
    public static void setGlobals(Environment globals) {
        ScriptRuntime.globals = globals;
    }

    // ---- values

    public static String text(Object value) {
        return value == null ? "none" : value.toString();
    }

    public static boolean equal(Object a, Object b) {
        if (a instanceof Double && b instanceof Number || a instanceof Number && b instanceof Double) return number(a) == number(b);
        return Objects.equals(a, b);
    }

    /** Whether a match case applies to a value */
    public static boolean matches(Object value, Object pattern) {
        return pattern instanceof RangeValue(long start, long end) && value instanceof Number ? number(value) >= start && number(value) <= end : equal(value, pattern);
    }

    public static RuntimeError noMatch(Object value) {
        return new RuntimeError(null, "No case matches " + text(value) + ".");
    }

    // for where Java needs a value
    public static Object throwNoMatch(Object value) {
        throw noMatch(value);
    }

    public static Object castFailed(String type) {
        throw new RuntimeError(null, "Cannot cast value to " + type + ".");
    }

    public static long hash(Object value) {
        return value.hashCode();
    }

    /** For a value that nothing uses, as Java only allows some expressions to be statements */
    public static void ignore(Object value) {}

    /** For a condition that never changes, as Java otherwise complains about code it knows can't be reached */
    public static boolean isTrue(boolean condition) {
        return condition;
    }

    // ---- numbers

    public static long divide(long a, long b) {
        if (b == 0) throw new RuntimeError(null, "Division by zero.");
        return a / b;
    }

    public static double divide(double a, double b) {
        if (b == 0) throw new RuntimeError(null, "Division by zero.");
        return a / b;
    }

    public static long modulo(long a, long b) {
        if (b == 0) throw new RuntimeError(null, "Modulo by zero.");
        return a % b;
    }

    public static double modulo(double a, double b) {
        if (b == 0) throw new RuntimeError(null, "Modulo by zero.");
        return a % b;
    }

    private static double number(Object value) {
        return ((Number) value).doubleValue();
    }

    public static Double toDecimal(Object value) {
        return value == null ? null : (Double) number(value);
    }

    /** Arithmetic on values whose type isn't known until the script runs, such as ones from an untyped list */
    public static Object calculate(Object a, char operator, Object b) {
        if (!(a instanceof Long || a instanceof Double) || !(b instanceof Long || b instanceof Double)) throw new RuntimeError(null, "Operands must be numbers.");
        if (a instanceof Long x && b instanceof Long y) {
            return switch (operator) {
                case '+' -> x + y;
                case '-' -> x - y;
                case '*' -> x * y;
                case '/' -> divide((long) x, (long) y);
                default -> modulo((long) x, (long) y);
            };
        }
        double x = number(a);
        double y = number(b);
        return switch (operator) {
            case '+' -> x + y;
            case '-' -> x - y;
            case '*' -> x * y;
            case '/' -> divide(x, y);
            default -> modulo(x, y);
        };
    }

    public static int compare(Object a, Object b) {
        Object difference = calculate(a, '-', b); // also checks that both are numbers
        return a instanceof Long x && b instanceof Long y ? Long.compare(x, y) : Double.compare((double) difference, 0);
    }

    /** For native code with a smaller number type than integer */
    public static int toInt(long value) {
        return (int) fit(value, Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    public static long fit(long value, long min, long max) {
        if (value < min || value > max) throw new RuntimeError(null, value + " doesn't fit, as this has to be from " + min + " to " + max + ".");
        return value;
    }

    // ---- types, which are null when they aren't known

    /** A value as an element of a collection whose type was only known as list, set or map when the value was put in */
    public static Object element(String type, Object value) {
        if (type == null) return value;
        Object element = switch (type) {
            case "integer" -> value == null ? (Object) 0L : value instanceof Long ? value : null;
            case "decimal" -> value == null ? (Object) 0.0 : value instanceof Number ? (Object) number(value) : null;
            case "boolean" -> value == null ? (Object) false : value instanceof Boolean ? value : null;
            case "string" -> value == null ? "" : value instanceof String ? value : null;
            default -> value;
        };
        if (element == null && value != null) throw new RuntimeError(null, "Expected an element of type '" + type + "' but found '" + text(value) + "'.");
        return element;
    }

    /** Gives a list, set or map that was made without a type the one it's stored as */
    public static TVList typed(TVList list, String type) {
        if (list == null || type.equals(list.elementType())) return list;
        list.values().replaceAll(value -> element(type, value));
        list.setElementType(type);
        return list;
    }

    public static TVSet typed(TVSet set, String type) {
        if (set == null || type.equals(set.elementType())) return set;
        List<Object> values = set.values().stream().map(value -> element(type, value)).toList();
        set.values().clear();
        set.values().addAll(values);
        set.setElementType(type);
        return set;
    }

    public static TVMap typed(TVMap map, String keyType, String valueType) {
        if (map == null || keyType.equals(map.keyType()) && valueType.equals(map.valueType())) return map;
        Map<Object, Object> entries = new LinkedHashMap<>(map.values());
        map.values().clear();
        entries.forEach((key, value) -> map.values().put(element(keyType, key), element(valueType, value)));
        map.setTypes(keyType, valueType);
        return map;
    }

    public static boolean isList(Object value, String type, Predicate<Object> fits) {
        return value instanceof TVList list && (list.elementType() != null ? list.elementType().equals(type) : fitsAll(list.values(), fits));
    }

    public static boolean isSet(Object value, String type, Predicate<Object> fits) {
        return value instanceof TVSet set && (set.elementType() != null ? set.elementType().equals(type) : fitsAll(set.values(), fits));
    }

    public static boolean isMap(Object value, String keyType, String valueType, Predicate<Object> fitsKey, Predicate<Object> fitsValue) {
        return value instanceof TVMap map && (map.keyType() != null && map.valueType() != null ? map.keyType().equals(keyType) && map.valueType().equals(valueType)
                : fitsAll(map.values().keySet(), fitsKey) && fitsAll(map.values().values(), fitsValue));
    }

    private static boolean fitsAll(Collection<Object> values, Predicate<Object> fits) {
        return values.stream().allMatch(value -> value == null || fits.test(value));
    }

    public static boolean isNumber(Object value) {
        return value instanceof Long || value instanceof Double;
    }

    public static boolean isFunction(Object value, String parameters, String returns) {
        return value instanceof ScriptFunction function && function.matches(parameters, returns);
    }

    // ---- native code

    public static NativeClass nativeClass(String name) {
        return Objects.requireNonNull(globals.getNativeClass(name), () -> "The native class '" + name + "' this script was compiled with is missing. Was ScriptRuntime.setGlobals called?");
    }

    public static NativeClass.ConstructorBinding<?> constructor(String className, int index) {
        return List.copyOf(nativeClass(className).constructors()).get(index);
    }

    public static TVScriptNativeFunction nativeFunction(String name) {
        return Objects.requireNonNull(globals.getNativeFunction(name), () -> "The native function '" + name + "' this script was compiled with is missing. Was ScriptRuntime.setGlobals called?");
    }

    /** The arguments of a binding that isn't a plain Java method, as name, value, name, value, ... */
    public static Map<String, Object> arguments(Object... namesAndValues) {
        Map<String, Object> arguments = new HashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) arguments.put((String) namesAndValues[i], namesAndValues[i + 1]);
        return arguments;
    }

    public static Object fromNative(Object value) {
        return switch (value) {
            case Integer number -> (Object) number.longValue();
            case Short number -> number.longValue();
            case Byte number -> number.longValue();
            case Float number -> number.doubleValue();
            case null, default -> value;
        };
    }

    // ---- loading and events

    /** Runs what's outside of the definitions of compiled scripts, in this order. They dispatch and listen to events on this bus */
    public static void load(EventBus events, List<Class<?>> scripts) {
        try {
            for (Class<?> script : scripts) script.getField("events$").set(null, events);
            for (Class<?> script : scripts) script.getMethod("load").invoke(null);
        } catch (InvocationTargetException | ExceptionInInitializerError e) {
            Throwable cause = e.getCause();
            while (cause instanceof ExceptionInInitializerError) cause = cause.getCause(); // of a variable that's used by another
            if (cause instanceof RuntimeException exception) throw exception;
            if (cause instanceof Error error) throw error;
            throw new IllegalStateException(cause);
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException("Not a compiled script", e);
        }
    }

    @SuppressWarnings("unchecked")
    public static <T> void subscribe(EventBus events, Class<T> type, Consumer<T> listener) {
        events.subscribe((Class<? extends Event>) type).handle(event -> listener.accept((T) event));
    }

    public static void dispatch(EventBus events, Object event) {
        try {
            events.publish((Event) event).now().join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException cause) throw cause;
            throw e;
        }
    }
}
