package com.terminalvelocitycabbage.tvscript.analysis;

import com.terminalvelocitycabbage.tvscript.analysis.Definitions.Definition;
import com.terminalvelocitycabbage.tvscript.ast.Statement.GenericParameter;

import java.util.List;
import java.util.stream.Collectors;

/**
 * What the type checker knows about a value. Printed the way it's written in scripts.
 */
public sealed interface Type {

    enum Basic implements Type {
        INTEGER, DECIMAL, BOOLEAN, STRING, RANGE, NONE, OBJECT,
        UNKNOWN; // fits everything: what an empty collection contains, or what an already reported error left behind

        @Override
        public String toString() {
            return name().toLowerCase();
        }
    }

    /** A list or set with one element type, or a map with its key and value types */
    record Collection(String kind, List<Type> elements) implements Type {
        @Override
        public String toString() {
            return kind + "[" + join(elements, "|") + "]";
        }
    }

    /** An object of a class or type, or anything with a trait. No arguments means they aren't known */
    record Named(Definition definition, List<Type> arguments) implements Type {
        @Override
        public String toString() {
            return definition.name() + (arguments.isEmpty() ? "" : "<" + join(arguments, ", ") + ">");
        }
    }

    /** A class, type or trait itself, as in Player.MAX_HEALTH */
    record Reference(Definition definition) implements Type {
        @Override
        public String toString() {
            return "class " + definition.name();
        }
    }

    /** The T of a class or function, inside of it */
    record Generic(GenericParameter parameter, List<Type> bounds) implements Type {
        @Override
        public boolean equals(Object other) {
            return other instanceof Generic generic && generic.parameter == parameter;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(parameter);
        }

        @Override
        public String toString() {
            return parameter.name().lexeme();
        }
    }

    /** A function, method or constructor. Native functions have a signature to show in errors */
    record Function(List<Parameter> parameters, Type returnType, List<GenericParameter> generics, String nativeSignature) implements Type {
        @Override
        public String toString() {
            return "(" + parameters.stream().map(parameter -> parameter.type() + (parameter.name() == null ? "" : " " + parameter.name())).collect(Collectors.joining(", "))
                    + ") -> " + returnType;
        }
    }

    static Function function(Type returnType, Parameter... parameters) {
        return new Function(List.of(parameters), returnType, List.of(), null);
    }

    /** The name is null when it can only be passed by position */
    record Parameter(String name, Type type, boolean isOptional) {}

    /** The type of a value once it's known to not be none */
    static Type present(Type type) {
        return type instanceof Optional optional ? optional.type() : type;
    }

    record Optional(Type type) implements Type {
        @Override
        public String toString() {
            return type + "?";
        }
    }

    private static String join(List<Type> types, String separator) {
        return types.stream().map(Type::toString).collect(Collectors.joining(separator));
    }
}
