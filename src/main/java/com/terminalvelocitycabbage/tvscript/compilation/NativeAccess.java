package com.terminalvelocitycabbage.tvscript.compilation;

import com.terminalvelocitycabbage.tvscript.analysis.Type;

import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * How generated code uses exposed Java members, whose numbers can be of types that scripts don't have.
 */
final class NativeAccess {

    private NativeAccess() {}

    /** Whether generated code can use a member itself. Otherwise it's called through its binding, like the interpreter does */
    static boolean isDirect(Executable member) {
        return Names.isAccessible(member.getDeclaringClass()) && Arrays.stream(member.getParameterTypes()).allMatch(NativeAccess::isUsable)
                && (!(member instanceof Method method) || isUsable(method.getReturnType()))
                && Arrays.stream(member.getExceptionTypes()).allMatch(type -> RuntimeException.class.isAssignableFrom(type) || Error.class.isAssignableFrom(type));
    }

    static boolean isDirect(Field field) {
        return Names.isAccessible(field.getDeclaringClass()) && isUsable(field.getType());
    }

    private static boolean isUsable(Class<?> type) {
        return type.isPrimitive() || Names.isAccessible(type);
    }

    static String toJava(Code[] values, Executable executable) {
        return IntStream.range(0, values.length).mapToObj(i -> toJava(values[i], executable.getParameterTypes()[i])).collect(Collectors.joining(", "));
    }

    static String toJava(Code value, Class<?> type) {
        String text = value.bare();
        if (type == int.class) return text.matches("\\d{1,9}L") ? text.replace("L", "") : "ScriptRuntime.toInt(" + text + ")";
        if (type == Integer.class) return "(Integer) ScriptRuntime.toInt(" + text + ")";
        if (type == short.class || type == Short.class) return "(short) ScriptRuntime.fit(" + text + ", Short.MIN_VALUE, Short.MAX_VALUE)";
        if (type == byte.class || type == Byte.class) return "(byte) ScriptRuntime.fit(" + text + ", Byte.MIN_VALUE, Byte.MAX_VALUE)";
        if (type == float.class || type == Float.class) return "(float) " + value.text();
        return text;
    }

    static Code fromJava(String text, Class<?> javaType, Type type) {
        if (javaType == void.class) return new Code(text, "void", type);
        if (javaType == int.class || javaType == short.class || javaType == byte.class) return new Code("((long) " + text + ")", "long", type);
        if (javaType == float.class) return new Code("((double) " + text + ")", "double", type);
        if (javaType == long.class || javaType == double.class || javaType == boolean.class) return new Code(text, javaType.getName(), type);
        if (Number.class.isAssignableFrom(javaType)) return new Code("ScriptRuntime.fromNative(" + text + ")", "Object", type);
        if (javaType == Boolean.class || javaType == String.class) return new Code(text, javaType.getSimpleName(), type);
        return new Code(text, javaType.getCanonicalName(), type);
    }
}
