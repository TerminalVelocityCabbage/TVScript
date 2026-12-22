package com.terminalvelocitycabbage.tvscript.compilation;

import com.terminalvelocitycabbage.tvscript.analysis.Type;

import java.util.Set;

/**
 * A value written in Java. Java knows less about some values than the script does: an element of a list is an Object with the type integer.
 * Anything but names, calls and literals is in parentheses.
 */
record Code(String text, String javaType, Type type) {

    private static final Set<String> PRIMITIVES = Set.of("long", "double", "boolean");

    static String boxed(String javaType) {
        return switch (javaType) {
            case "long" -> "Long";
            case "double" -> "Double";
            case "boolean" -> "Boolean";
            default -> javaType;
        };
    }

    boolean isPrimitive() {
        return PRIMITIVES.contains(javaType);
    }

    /** Whether using it several times is the same as using it once */
    boolean isName() {
        return text.matches("[\\w$.]+");
    }

    Code cast(String target) {
        if (target.equals(javaType) || target.equals("Object") && !isPrimitive()) return new Code(text, javaType, type);
        // Java only converts between types that could be related
        boolean isDirect = javaType.equals("Object") || target.equals("Object") || isPrimitive() || PRIMITIVES.contains(target)
                && boxed(target).equals(javaType);
        return new Code("((" + target + ") " + (isDirect ? "" : "(Object) ") + text + ")", target, type);
    }

    /** Without the parentheses around all of it, for where nothing is next to it */
    String bare() {
        if (!text.startsWith("(")) return text;
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"') {
                for (i++; text.charAt(i) != '"'; i++) if (text.charAt(i) == '\\') i++;
            } else if (c == '(') {
                depth++;
            } else if (c == ')' && --depth == 0) {
                return i == text.length() - 1 ? text.substring(1, i) : text;
            }
        }
        return text;
    }
}
