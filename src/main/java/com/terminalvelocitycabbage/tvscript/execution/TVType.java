package com.terminalvelocitycabbage.tvscript.execution;

import com.terminalvelocitycabbage.tvscript.parsing.TokenType;

import java.util.Map;
import java.util.Set;

public final class TVType {

    public static final TVType INTEGER = primitive(TokenType.TYPE_INTEGER, "integer");
    public static final TVType DECIMAL = primitive(TokenType.TYPE_DECIMAL, "decimal");
    public static final TVType STRING = primitive(TokenType.TYPE_STRING, "string");
    public static final TVType BOOLEAN = primitive(TokenType.TYPE_BOOLEAN, "boolean");
    public static final TVType NONE = primitive(TokenType.NONE, "none");

    private enum Kind {
        PRIMITIVE,
        SELF,
        REF,
        JAVA
    }

    private final Kind kind;
    private final TokenType primitiveTokenType;
    private final String primitiveName;
    private final NativeClass reference;
    private final Class<?> javaClass;

    private TVType(Kind kind, TokenType primitiveTokenType, String primitiveName, NativeClass reference, Class<?> javaClass) {
        this.kind = kind;
        this.primitiveTokenType = primitiveTokenType;
        this.primitiveName = primitiveName;
        this.reference = reference;
        this.javaClass = javaClass;
    }

    private static TVType primitive(TokenType tokenType, String name) {
        return new TVType(Kind.PRIMITIVE, tokenType, name, null, null);
    }

    public static TVType self() {
        return new TVType(Kind.SELF, null, "self", null, null);
    }

    /** What a Java type is in scripts. Classes other than the ones for basic types have to be exposed too */
    public static TVType of(Class<?> javaClass) {
        if (javaClass == void.class) return NONE;
        if (javaClass == boolean.class || javaClass == Boolean.class) return BOOLEAN;
        if (javaClass == String.class) return STRING;
        if (Set.of(long.class, int.class, short.class, byte.class, Long.class, Integer.class, Short.class, Byte.class).contains(javaClass)) return INTEGER;
        if (Set.of(double.class, float.class, Double.class, Float.class).contains(javaClass)) return DECIMAL;
        return new TVType(Kind.JAVA, null, javaClass.getSimpleName(), null, javaClass);
    }

    public static TVType ref(NativeClass nativeClass) {
        if (nativeClass == null) {
            throw new IllegalArgumentException("Native class reference cannot be null.");
        }
        return new TVType(Kind.REF, null, nativeClass.scriptName(), nativeClass, null);
    }

    public ResolvedType resolve(NativeClass owner, Map<String, NativeClass> registeredClasses) {
        return switch (kind) {
            case PRIMITIVE -> new ResolvedType(primitiveTokenType, null, null);
            case SELF -> {
                if (owner == null) {
                    throw new IllegalStateException("Cannot resolve self type without owner class.");
                }
                yield new ResolvedType(TokenType.CLASS, owner.scriptName(), owner);
            }
            case REF -> {
                if (reference == null) {
                    throw new IllegalStateException("Missing native class reference.");
                }
                NativeClass resolved = registeredClasses.get(reference.scriptName());
                if (resolved == null) {
                    throw new IllegalStateException("Unresolved native type reference '" + reference.scriptName() + "'.");
                }
                yield new ResolvedType(TokenType.CLASS, resolved.scriptName(), resolved);
            }
            case JAVA -> {
                NativeClass resolved = registeredClasses.values().stream().filter(other -> other.javaClass() == javaClass).findFirst().orElseThrow(() -> new IllegalStateException(
                        owner.scriptName() + " uses " + javaClass.getName() + ", which scripts can't use. Expose that class too, or don't expose what uses it."));
                yield new ResolvedType(TokenType.CLASS, resolved.scriptName(), resolved);
            }
        };
    }

    @Override
    public String toString() {
        if (kind == Kind.PRIMITIVE || kind == Kind.JAVA) {
            return primitiveName;
        }
        if (kind == Kind.SELF) {
            return "self";
        }
        return reference.scriptName();
    }

    public record ResolvedType(TokenType tokenType, String namedType, NativeClass nativeClass) {
    }
}