package com.terminalvelocitycabbage.tvscript.execution;

import java.lang.reflect.Executable;
import java.lang.reflect.InvocationTargetException;
import java.util.Map;
import java.util.concurrent.Callable;

import static com.terminalvelocitycabbage.tvscript.runtime.ScriptRuntime.fit;

/**
 * Lets the interpreter call exposed Java members. Compiled scripts call them directly instead.
 */
final class NativeCalls {

    private NativeCalls() {}

    static <T> T call(Callable<T> action) {
        try {
            return action.call();
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException cause) throw cause;
            throw new IllegalStateException(e.getCause());
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static Object[] arguments(Executable executable, String[] names, Map<String, Object> arguments) {
        Object[] values = new Object[names.length];
        for (int i = 0; i < names.length; i++) values[i] = toJava(arguments.get(names[i]), executable.getParameterTypes()[i]);
        return values;
    }

    // Scripts only have 64-bit numbers
    static Object toJava(Object value, Class<?> type) {
        if (value instanceof Long number) {
            if (type == int.class || type == Integer.class) return (int) fit(number, Integer.MIN_VALUE, Integer.MAX_VALUE);
            if (type == short.class || type == Short.class) return (short) fit(number, Short.MIN_VALUE, Short.MAX_VALUE);
            if (type == byte.class || type == Byte.class) return (byte) fit(number, Byte.MIN_VALUE, Byte.MAX_VALUE);
        }
        if (value instanceof Number number) {
            if (type == float.class || type == Float.class) return number.floatValue();
            if (type == double.class || type == Double.class) return number.doubleValue();
        }
        return value;
    }
}
