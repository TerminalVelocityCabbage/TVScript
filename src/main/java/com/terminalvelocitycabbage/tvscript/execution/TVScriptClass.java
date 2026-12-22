package com.terminalvelocitycabbage.tvscript.execution;

import com.terminalvelocitycabbage.tvscript.ast.Statement.VarStatement;
import com.terminalvelocitycabbage.tvscript.ast.Statement.FunctionStatement.Parameter;
import com.terminalvelocitycabbage.tvscript.errors.RuntimeError;
import com.terminalvelocitycabbage.tvscript.parsing.TokenType;
import com.terminalvelocitycabbage.tvscript.parsing.Token;
import com.terminalvelocitycabbage.tvscript.util.AstUtils;

import com.terminalvelocitycabbage.tvscript.execution.values.ScriptValue;

import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class TVScriptClass implements ScriptValue {
    static final Object MISSING_MEMBER = new Object();

    final String name;
    final TVScriptClass superclass;
    final List<TVScriptTrait> traits;
    final List<VarStatement> fields;
    final Map<String, TVScriptFunction> methods;
    final Map<String, TVScriptFunction> staticMethods;
    final List<TVScriptFunction> constructors;
    final Map<String, List<TVScriptFunction>> operators;
    final boolean isType;
    final NativeClass nativeClass;
    final Map<String, Object> classConstants = new HashMap<>();
    Environment scope; // what this class's members close over, see StatementInterpreter.memberScope

    private final Map<Object, TVScriptInstance> nativeWrapperCache = new IdentityHashMap<>();

    public TVScriptClass(String name,
                         TVScriptClass superclass,
                         List<TVScriptTrait> traits,
                         List<VarStatement> fields,
                         Map<String, TVScriptFunction> methods,
                         Map<String, TVScriptFunction> staticMethods,
                         List<TVScriptFunction> constructors,
                         Map<String, List<TVScriptFunction>> operators,
                         boolean isType,
                         NativeClass nativeClass) {
        this.name = name;
        this.superclass = superclass;
        this.traits = traits;
        this.fields = fields;
        this.methods = methods;
        this.staticMethods = staticMethods;
        this.constructors = constructors;
        this.operators = operators;
        this.isType = isType;
        this.nativeClass = nativeClass;
        if (nativeClass != null) nativeClass.constants().values().forEach(constant -> classConstants.put(constant.name(), constant.value()));
    }

    public TVScriptInstance instantiate(Interpreter interpreter, Map<String, Object> arguments, Token callToken) {
        if (resolveNativeClass() != null) {
            return instantiateNative(interpreter, arguments, callToken);
        }

        TVScriptInstance instance = new TVScriptInstance(this, interpreter, null);

        initializeFields(instance, interpreter);

        if (isType) {
            applyTypeArguments(instance, interpreter, arguments, callToken);
            return instance;
        }

        construct(instance, interpreter, arguments, callToken);

        return instance;
    }

    // Runs the constructor of this class that fits the arguments on an instance of it or of a subclass
    void construct(TVScriptInstance instance, Interpreter interpreter, Map<String, Object> arguments, Token callToken) {
        if (constructors.isEmpty() && arguments.isEmpty()) {
            if (superclass != null) superclass.construct(instance, interpreter, arguments, callToken);
            return;
        }
        TVScriptFunction constructor = findBestConstructor(arguments, callToken);
        if (superclass != null && superclass.resolveNativeClass() == null && !constructor.callsSuperConstructor()) {
            superclass.construct(instance, interpreter, Map.of(), callToken);
        }
        constructor.bind(instance).call(interpreter, arguments, callToken);
    }

    private TVScriptInstance instantiateNative(Interpreter interpreter, Map<String, Object> arguments, Token callToken) {
        NativeClass boundNativeClass = resolveNativeClass();
        if (boundNativeClass == null) {
            throw new RuntimeError(callToken, "Native class binding for '" + name + "' was not found.");
        }
        NativeClass.ConstructorBinding<?> constructor = findBestNativeConstructor(boundNativeClass, arguments, callToken);
        Map<String, Object> preparedArguments = prepareNativeArguments(boundNativeClass, constructor.parameters(), arguments, callToken, interpreter);
        Object nativeObject = constructor.create(preparedArguments);
        return wrapNativeInstance(nativeObject, interpreter);
    }

    public TVScriptInstance wrapNativeInstance(Object nativeObject, Interpreter interpreter) {
        if (nativeObject == null) {
            throw new IllegalArgumentException("Native object cannot be null.");
        }

        NativeClass boundNativeClass = resolveNativeClass();
        if (boundNativeClass == null) {
            throw new IllegalStateException("Class '" + name + "' is not bound to a native class.");
        }
        if (!boundNativeClass.javaClass().isInstance(nativeObject)) {
            throw new IllegalStateException("Object of type '" + nativeObject.getClass().getName()
                    + "' cannot be wrapped as native class '" + boundNativeClass.scriptName() + "'.");
        }

        TVScriptInstance cached = nativeWrapperCache.get(nativeObject);
        if (cached != null) {
            return cached;
        }

        TVScriptInstance instance = new TVScriptInstance(this, interpreter, nativeObject);
        initializeFields(instance, interpreter);
        nativeWrapperCache.put(nativeObject, instance);
        return instance;
    }

    private void initializeFields(TVScriptInstance instance, Interpreter interpreter) {
        if (superclass != null) {
            superclass.initializeFields(instance, interpreter);
        }

        for (VarStatement field : fields) {
            if (!field.isShared()) instance.defineField(field.name(), interpreter.initialValue(field, scope));
        }
    }

    /** The value as it's stored in a field, or an error if there's no such field */
    Object convertField(Interpreter interpreter, Token name, Object value) {
        for (VarStatement field : fields) {
            if (field.name().lexeme().equals(name.lexeme()) && !field.isShared()) return interpreter.convert(field.type(), value, name, scope);
        }
        if (superclass == null) throw new RuntimeError(name, "Undefined property '" + name.lexeme() + "'.");
        return superclass.convertField(interpreter, name, value);
    }

    private void applyTypeArguments(TVScriptInstance instance, Interpreter interpreter, Map<String, Object> arguments, Token callToken) {
        Map<String, VarStatement> fieldMap = new HashMap<>();
        for (VarStatement field : fields) {
            fieldMap.put(field.name().lexeme(), field);
        }

        // fields are the parameters of a type, in the order they're declared
        List<String> fieldNames = fields.stream().map(field -> field.name().lexeme()).toList();
        for (Map.Entry<String, Object> entry : AstUtils.nameArguments(arguments, fieldNames).entrySet()) {
            VarStatement field = fieldMap.get(entry.getKey());
            if (field == null) {
                throw new RuntimeError(callToken, "Unknown field " + AstUtils.describeArgument(entry.getKey()) + " for type '" + name + "'.");
            }
            instance.defineField(field.name(), interpreter.convert(field.type(), entry.getValue(), callToken, scope));
        }
    }

    private TVScriptFunction findBestConstructor(Map<String, Object> arguments, Token callToken) {
        TVScriptFunction bestMatch = null;
        boolean ambiguous = false;

        for (TVScriptFunction constructor : constructors) {
            if (isCandidate(constructor, AstUtils.nameArguments(arguments, constructor.parameterNames()))) {
                ambiguous = bestMatch != null && constructor.arity() == bestMatch.arity();
                if (bestMatch == null || constructor.arity() < bestMatch.arity()) bestMatch = constructor;
            }
        }

        // types don't decide, so passing the same number of arguments by position can fit several
        if (ambiguous) {
            throw new RuntimeError(callToken, "Several constructors of " + name + " fit these arguments. Name the arguments to choose one.");
        }

        if (bestMatch == null) {
            throw new RuntimeError(callToken, "No matching constructor found for " + name + " with provided arguments.");
        }

        return bestMatch;
    }

    private NativeClass.ConstructorBinding<?> findBestNativeConstructor(NativeClass boundNativeClass,
                                                                        Map<String, Object> arguments,
                                                                        Token callToken) {
        for (NativeClass.ConstructorBinding<?> constructor : boundNativeClass.constructors()) {
            if (isNativeCandidate(constructor.parameters(), arguments)) {
                return constructor;
            }
        }
        throw new RuntimeError(callToken, "No matching constructor found for " + name + " with provided arguments.");
    }

    private boolean isCandidate(TVScriptFunction constructor, Map<String, Object> arguments) {
        for (String argName : arguments.keySet()) {
            boolean found = false;
            for (Parameter param : constructor.parameters()) {
                if (param.name().lexeme().equals(argName)) {
                    found = true;
                    break;
                }
            }
            if (!found) return false;
        }

        for (Parameter param : constructor.parameters()) {
            if (param.defaultValue() == null && !arguments.containsKey(param.name().lexeme())) {
                return false;
            }
        }

        return true;
    }

    private boolean isNativeCandidate(List<NativeClass.Parameter> parameters, Map<String, Object> arguments) {
        Set<String> parameterNames = new HashSet<>();
        for (NativeClass.Parameter parameter : parameters) {
            parameterNames.add(parameter.name());
        }

        for (String key : arguments.keySet()) {
            if (key.startsWith("$")) {
                int index;
                try {
                    index = Integer.parseInt(key.substring(1));
                } catch (NumberFormatException ex) {
                    return false;
                }
                if (index < 0 || index >= parameters.size()) {
                    return false;
                }
            } else if (!parameterNames.contains(key)) {
                return false;
            }
        }

        for (int i = 0; i < parameters.size(); i++) {
            NativeClass.Parameter parameter = parameters.get(i);
            if (!arguments.containsKey(parameter.name()) && !arguments.containsKey("$" + i)) {
                return false;
            }
        }

        return true;
    }

    private Map<String, Object> prepareNativeArguments(NativeClass owner,
                                                       List<NativeClass.Parameter> parameters,
                                                       Map<String, Object> arguments,
                                                       Token callToken,
                                                       Interpreter interpreter) {
        Map<String, Object> prepared = new HashMap<>();

        for (int i = 0; i < parameters.size(); i++) {
            NativeClass.Parameter parameter = parameters.get(i);
            Object provided;
            if (arguments.containsKey(parameter.name())) {
                provided = arguments.get(parameter.name());
            } else if (arguments.containsKey("$" + i)) {
                provided = arguments.get("$" + i);
            } else {
                throw new RuntimeError(callToken, "Missing required argument '" + parameter.name() + "'.");
            }

            Object nativeValue = interpreter.toNativeValue(provided);
            TVType.ResolvedType resolvedType = owner.resolveType(parameter.type());
            if (resolvedType.nativeClass() != null && nativeValue != null
                    && !resolvedType.nativeClass().javaClass().isInstance(nativeValue)) {
                throw new RuntimeError(callToken,
                        "Argument '" + parameter.name() + "' expected native type '" + resolvedType.namedType() + "'.");
            }
            prepared.put(parameter.name(), nativeValue);
        }

        for (String key : arguments.keySet()) {
            if (key.startsWith("$")) {
                int index;
                try {
                    index = Integer.parseInt(key.substring(1));
                } catch (NumberFormatException ex) {
                    throw new RuntimeError(callToken, "Invalid positional argument key '" + key + "'.");
                }
                if (index < 0 || index >= parameters.size()) {
                    throw new RuntimeError(callToken, "Unexpected positional argument index '" + index + "'.");
                }
            } else {
                boolean exists = false;
                for (NativeClass.Parameter parameter : parameters) {
                    if (parameter.name().equals(key)) {
                        exists = true;
                        break;
                    }
                }
                if (!exists) {
                    throw new RuntimeError(callToken, "Unexpected named argument '" + key + "'.");
                }
            }
        }

        return prepared;
    }

    @Override
    public Object get(Interpreter interpreter, Token name) {
        for (TVScriptClass owner = this; owner != null; owner = owner.superclass) {
            VarStatement field = owner.findSharedField(name.lexeme());
            if (field == null) continue;
            // initialized when first used, so that classes can use each other's shared fields in any order
            if (!owner.classConstants.containsKey(name.lexeme())) {
                owner.classConstants.put(name.lexeme(), interpreter.initialValue(field, owner.scope));
            }
            return owner.classConstants.get(name.lexeme());
        }
        Object member = getClassMember(name.lexeme(), interpreter);
        if (member != MISSING_MEMBER) return member;
        throw new RuntimeError(name, "Undefined shared member '" + name.lexeme() + "'.");
    }

    @Override
    public void set(Interpreter interpreter, Token name, Object value) {
        for (TVScriptClass owner = this; owner != null; owner = owner.superclass) {
            VarStatement field = owner.findSharedField(name.lexeme());
            if (field == null) continue;
            if (field.isConst()) throw new RuntimeError(name, "Cannot assign to constant field '" + name.lexeme() + "'.");
            owner.classConstants.put(name.lexeme(), interpreter.convert(field.type(), value, name, owner.scope));
            return;
        }
        throw new RuntimeError(name, "Undefined shared field '" + name.lexeme() + "'.");
    }

    private VarStatement findSharedField(String name) {
        for (VarStatement field : fields) {
            if (field.isShared() && field.name().lexeme().equals(name)) return field;
        }
        return null;
    }

    public Object getClassMember(String memberName, Interpreter interpreter) {
        TVScriptFunction staticMethod = findStaticMethod(memberName);
        if (staticMethod != null) {
            return staticMethod;
        }
        if (classConstants.containsKey(memberName)) {
            return interpreter.toScriptValue(classConstants.get(memberName));
        }
        NativeClass.MethodBinding<?> method = nativeClass == null ? null : nativeClass.methods().get(memberName);
        return method != null && method.isShared() ? nativeMethod(method, null) : MISSING_MEMBER;
    }

    public Object getNativeInstanceMember(TVScriptInstance instance, Token nameToken, Interpreter interpreter) {
        NativeClass boundNativeClass = resolveNativeClass();
        if (boundNativeClass == null) {
            return MISSING_MEMBER;
        }

        Object nativeObject = instance.getNativeObject();
        if (nativeObject == null) {
            return MISSING_MEMBER;
        }

        NativeClass.PropertyBinding<?> property = boundNativeClass.properties().get(nameToken.lexeme());
        if (property != null) {
            return interpreter.toScriptValue(property.get(nativeObject));
        }

        NativeClass.MethodBinding<?> nativeMethod = boundNativeClass.methods().get(nameToken.lexeme());
        return nativeMethod != null && !nativeMethod.isShared() ? nativeMethod(nativeMethod, nativeObject) : MISSING_MEMBER;
    }

    // The object is null for a static method
    private TVScriptCallable nativeMethod(NativeClass.MethodBinding<?> method, Object nativeObject) {
        return new TVScriptCallable() {
            @Override
            public int arity() {
                return method.parameters().size();
            }

            @Override
            public Object call(Interpreter interpreter, Map<String, Object> arguments, Token callToken) {
                Map<String, Object> prepared = prepareNativeArguments(resolveNativeClass(), method.parameters(), arguments, callToken, interpreter);
                return interpreter.toScriptValue(method.invoke(nativeObject, prepared));
            }

            @Override
            public String toString() {
                return "<native method " + method.name() + ">";
            }
        };
    }

    public boolean setNativeInstanceProperty(TVScriptInstance instance, Token nameToken, Object value, Interpreter interpreter) {
        NativeClass boundNativeClass = resolveNativeClass();
        if (boundNativeClass == null) {
            return false;
        }

        NativeClass.PropertyBinding<?> property = boundNativeClass.properties().get(nameToken.lexeme());
        if (property == null) {
            return false;
        }

        Object nativeObject = instance.getNativeObject();
        if (nativeObject == null) {
            throw new RuntimeError(nameToken, "Native instance for class '" + name + "' was not initialized.");
        }

        TVType.ResolvedType resolvedType = boundNativeClass.resolveType(property.type());
        Object nativeValue = interpreter.toNativeValue(value);
        if (resolvedType.nativeClass() != null && nativeValue != null
                && !resolvedType.nativeClass().javaClass().isInstance(nativeValue)) {
            throw new RuntimeError(nameToken,
                    "Property '" + nameToken.lexeme() + "' expected native type '" + resolvedType.namedType() + "'.");
        }
        property.set(nativeObject, nativeValue);
        return true;
    }

    private NativeClass resolveNativeClass() {
        if (nativeClass != null) {
            return nativeClass;
        }
        if (superclass != null) {
            return superclass.resolveNativeClass();
        }
        return null;
    }

    TVScriptFunction findMethod(String name) {
        if (name.equals("constructor")) {
            return constructors.isEmpty() ? null : constructors.get(0);
        }

        if (methods.containsKey(name)) {
            return methods.get(name);
        }
        return findInheritedMethod(name);
    }

    // The method super.name() calls: the superclass's, or else a trait's default
    TVScriptFunction findInheritedMethod(String name) {
        TVScriptFunction method = superclass != null ? superclass.findMethod(name) : null;
        return method != null ? method : TVScriptTrait.findDefaultMethod(traits, name);
    }

    TVScriptFunction findStaticMethod(String name) {
        TVScriptFunction method = staticMethods.get(name);
        return method == null && superclass != null ? superclass.findStaticMethod(name) : method;
    }

    // The first overload whose parameters fit. Integers also fit decimals, but only if nothing takes integers
    TVScriptFunction findOperator(String operatorName, Object left, Object right, Interpreter interpreter) {
        List<TVScriptFunction> overloads = operators.getOrDefault(operatorName, List.of());
        return interpreter.in(scope, () -> {
            for (boolean widen : new boolean[]{false, true}) {
                for (TVScriptFunction function : overloads) {
                    List<Parameter> parameters = function.parameters();
                    if (fits(parameters.getLast(), right, widen, interpreter) && (parameters.size() == 1 || fits(parameters.getFirst(), left, widen, interpreter))) return function;
                }
            }
            return null;
        });
    }

    private static boolean fits(Parameter parameter, Object value, boolean widen, Interpreter interpreter) {
        return interpreter.matchesTypeName(value, parameter.type().lexeme()) && (widen || parameter.type().type() != TokenType.TYPE_DECIMAL || value instanceof Double);
    }

    @Override
    public String toString() {
        return name;
    }
}
