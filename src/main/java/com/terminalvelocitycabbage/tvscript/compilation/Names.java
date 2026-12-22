package com.terminalvelocitycabbage.tvscript.compilation;

import com.terminalvelocitycabbage.tvscript.analysis.Definitions.Definition;
import com.terminalvelocitycabbage.tvscript.analysis.Definitions.Script;
import com.terminalvelocitycabbage.tvscript.analysis.Type;
import com.terminalvelocitycabbage.tvscript.analysis.TypeChecker;
import com.terminalvelocitycabbage.tvscript.ast.Statement.EventStatement;
import com.terminalvelocitycabbage.tvscript.execution.NativeClass;

import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

/**
 * What the things in scripts are called in Java. Names stay the same, except that a $ is added where Java or the generated code already
 * uses one. Scripts can't have a $ in a name, so everything the compiler makes up has one.
 */
final class Names {

    static final String PACKAGE = "scripts";

    private static final Set<String> USED_BY_JAVA = Set.of("_", "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const", "continue",
            "default", "do", "double", "else", "enum", "extends", "final", "finally", "float", "for", "goto", "if", "implements", "import", "instanceof", "int",
            "interface", "long", "native", "new", "package", "private", "protected", "public", "return", "short", "static", "strictfp", "super", "switch",
            "synchronized", "this", "throw", "throws", "transient", "try", "void", "volatile", "while", "true", "false", "null",
            // not allowed as the name of a class, or in front of some statements
            "var", "yield", "record", "sealed", "permits", "when",
            // methods of every object
            "getClass", "notify", "notifyAll", "wait", "clone", "finalize", "equals", "hashCode", "toString",
            // what generated code refers to by its short name
            "Object", "String", "Long", "Double", "Boolean", "Integer", "Short", "Byte", "Float", "Override", "Void", "System", "Record", "Enum",
            "ScriptRuntime", "ScriptFunction", "MISSING", "MAX_PARAMETERS", "TVList", "TVSet", "TVMap", "RangeValue", "NativeClass", "TVScriptNativeFunction", "Event", "EventBus",
            PACKAGE);

    private final TypeChecker checker;
    private final Set<String> nativePackages = new HashSet<>();

    Names(TypeChecker checker, Collection<NativeClass> nativeClasses) {
        this.checker = checker;
        for (NativeClass nativeClass : nativeClasses) nativePackages.add(nativeClass.javaClass().getName().split("\\.")[0]);
    }

    String of(String name) {
        return USED_BY_JAVA.contains(name) || nativePackages.contains(name) || name.endsWith("Script") ? name + "$" : name;
    }

    // ---- scripts are classes, and what they define is inside of them

    String packageOf(Script script) {
        int lastDot = script.id.lastIndexOf('.');
        StringBuilder name = new StringBuilder(PACKAGE);
        if (lastDot != -1) for (String folder : script.id.substring(0, lastDot).split("\\.")) name.append('.').append(of(identifier(folder)));
        return name.toString();
    }

    String classOf(Script script) {
        String name = identifier(script.id.substring(script.id.lastIndexOf('.') + 1));
        return Character.toUpperCase(name.charAt(0)) + name.substring(1) + "Script";
    }

    String fullClassOf(Script script) {
        return packageOf(script) + "." + classOf(script);
    }

    // files and folders can be called things that classes can't
    private static String identifier(String name) {
        name = name.replaceAll("\\W", "_");
        return name.isEmpty() || Character.isDigit(name.charAt(0)) ? "_" + name : name;
    }

    /** How a definition is referred to in the class of a script */
    String of(Definition definition, Script from) {
        return (definition.script == from ? classOf(from) : fullClassOf(definition.script)) + "." + simple(definition);
    }

    String simple(Definition definition) {
        boolean isTaken = definition.statement instanceof EventStatement && definition.script.definitions.containsKey(definition.name());
        return of(definition.name()) + (isTaken ? "$Event" : "");
    }

    // ---- types

    /** The Java class of a native class, or Object if generated code can't use it */
    static String of(NativeClass nativeClass) {
        return isAccessible(nativeClass.javaClass()) ? nativeClass.javaClass().getCanonicalName() : "Object";
    }

    static boolean isAccessible(Class<?> type) {
        for (Class<?> outer = type; outer != null; outer = outer.getEnclosingClass()) {
            if (!Modifier.isPublic(outer.getModifiers()) || outer.getCanonicalName() == null) return false;
        }
        return true;
    }

    String type(Type type, Script from) {
        return switch (type) {
            case Type.Basic basic -> switch (basic) {
                case INTEGER -> "long";
                case DECIMAL -> "double";
                case BOOLEAN -> "boolean";
                case STRING -> "String";
                case RANGE -> "RangeValue";
                case NONE, OBJECT, UNKNOWN -> "Object";
            };
            case Type.Optional optional -> Code.boxed(type(optional.type(), from));
            case Type.Collection collection -> switch (collection.kind()) {
                case "list" -> "TVList";
                case "set" -> "TVSet";
                default -> "TVMap";
            };
            case Type.Named named -> checker.nativeClass(named.definition()) != null ? of(checker.nativeClass(named.definition())) : of(named.definition(), from);
            case Type.Generic generic -> generic.bounds().isEmpty() ? "Object" : type(generic.bounds().getFirst(), from);
            case Type.Function function -> "ScriptFunction";
            case Type.Reference reference -> "Object";
        };
    }
}
