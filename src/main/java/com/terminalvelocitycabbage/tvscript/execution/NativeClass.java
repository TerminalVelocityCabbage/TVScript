package com.terminalvelocitycabbage.tvscript.execution;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.IntStream;
import java.util.stream.Stream;

public final class NativeClass {

    @FunctionalInterface
    public interface NativeConstructor<T> {
        T create(Map<String, Object> arguments);
    }

    @FunctionalInterface
    public interface NativeMethod<T> {
        Object invoke(T self, Map<String, Object> arguments);
    }

    public record Parameter(String name, TVType type) {
        public Parameter {
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("Parameter name cannot be blank.");
            }
            if (type == null) {
                throw new IllegalArgumentException("Parameter type cannot be null.");
            }
        }
    }

    public static final class ConstructorBinding<T> {
        private final List<Parameter> parameters;
        private final NativeConstructor<T> constructor;
        private final Constructor<?> javaConstructor;

        private ConstructorBinding(List<Parameter> parameters, NativeConstructor<T> constructor, Constructor<?> javaConstructor) {
            this.parameters = List.copyOf(parameters);
            this.constructor = constructor;
            this.javaConstructor = javaConstructor;
        }

        /** What compiled scripts call instead of the callback, or null if it's more than a plain Java constructor */
        public Constructor<?> javaConstructor() {
            return javaConstructor;
        }

        public List<Parameter> parameters() {
            return parameters;
        }

        public Object create(Map<String, Object> arguments) {
            return constructor.create(arguments);
        }
    }

    public static final class PropertyBinding<T> {
        private final String name;
        private final TVType type;
        private final Function<T, ?> getter;
        private final BiConsumer<T, ?> setter;
        private final Member javaGetter;
        private final Member javaSetter;

        private PropertyBinding(String name, TVType type, Function<T, ?> getter, BiConsumer<T, ?> setter, Member javaGetter, Member javaSetter) {
            this.name = name;
            this.type = type;
            this.getter = getter;
            this.setter = setter;
            this.javaGetter = javaGetter;
            this.javaSetter = javaSetter;
        }

        /** The Field or Method that compiled scripts use instead of the callback, or null if there's only a callback */
        public Member javaGetter() {
            return javaGetter;
        }

        public Member javaSetter() {
            return javaSetter;
        }

        public boolean isReadOnly() {
            return setter == null;
        }

        public String name() {
            return name;
        }

        public TVType type() {
            return type;
        }

        @SuppressWarnings("unchecked")
        public Object get(Object instance) {
            return getter.apply((T) instance);
        }

        @SuppressWarnings("unchecked")
        public void set(Object instance, Object value) {
            ((BiConsumer<T, Object>) setter).accept((T) instance, value);
        }
    }

    public static final class ConstantBinding {
        private final String name;
        private final TVType type;
        private final Object value;
        private final Field javaField;

        private ConstantBinding(String name, TVType type, Object value, Field javaField) {
            this.name = name;
            this.type = type;
            this.value = value;
            this.javaField = javaField;
        }

        /** The field that compiled scripts read, or null if there's only a value */
        public Field javaField() {
            return javaField;
        }

        public String name() {
            return name;
        }

        public TVType type() {
            return type;
        }

        public Object value() {
            return value;
        }
    }

    public static final class MethodBinding<T> {
        private final String name;
        private final List<Parameter> parameters;
        private final TVType returnType;
        private final NativeMethod<T> method;
        private final Method javaMethod;

        private MethodBinding(String name, List<Parameter> parameters, TVType returnType, NativeMethod<T> method, Method javaMethod) {
            this.name = name;
            this.parameters = List.copyOf(parameters);
            this.returnType = returnType;
            this.method = method;
            this.javaMethod = javaMethod;
        }

        /** What compiled scripts call instead of the callback, or null if it's more than a plain Java method */
        public Method javaMethod() {
            return javaMethod;
        }

        /** Whether it belongs to the class instead of an object, as static methods do */
        public boolean isShared() {
            return javaMethod != null && Modifier.isStatic(javaMethod.getModifiers());
        }

        public String name() {
            return name;
        }

        public List<Parameter> parameters() {
            return parameters;
        }

        public TVType returnType() {
            return returnType;
        }

        @SuppressWarnings("unchecked")
        public Object invoke(Object self, Map<String, Object> arguments) {
            return method.invoke((T) self, arguments);
        }
    }

    private final String scriptName;
    private final Class<?> javaClass;
    private final List<ConstructorBinding<?>> constructors;
    private final Map<String, PropertyBinding<?>> properties;
    private final Map<String, ConstantBinding> constants;
    private final Map<String, MethodBinding<?>> methods;
    private Map<String, NativeClass> resolvedTypes = null;

    private NativeClass(String scriptName,
                        Class<?> javaClass,
                        List<ConstructorBinding<?>> constructors,
                        Map<String, PropertyBinding<?>> properties,
                        Map<String, ConstantBinding> constants,
                        Map<String, MethodBinding<?>> methods) {
        this.scriptName = scriptName;
        this.javaClass = javaClass;
        this.constructors = List.copyOf(constructors);
        this.properties = Collections.unmodifiableMap(new LinkedHashMap<>(properties));
        this.constants = Collections.unmodifiableMap(new LinkedHashMap<>(constants));
        this.methods = Collections.unmodifiableMap(new LinkedHashMap<>(methods));
    }

    public static <T> Builder<T> builder(String scriptName, Class<T> javaClass) {
        return new Builder<>(scriptName, javaClass);
    }

    /** Makes a Java class usable in scripts by its own name. Only the members named after this are, and their types are read from Java */
    public static <T> Builder<T> expose(Class<T> javaClass) {
        return builder(javaClass.getSimpleName(), javaClass);
    }

    public static Parameter param(String name, TVType type) {
        return new Parameter(name, type);
    }

    public static List<Parameter> params(Parameter... parameters) {
        return parameters == null ? List.of() : List.of(parameters);
    }

    public String scriptName() {
        return scriptName;
    }

    public Class<?> javaClass() {
        return javaClass;
    }

    public Collection<ConstructorBinding<?>> constructors() {
        return constructors;
    }

    public Map<String, PropertyBinding<?>> properties() {
        return properties;
    }

    public Map<String, ConstantBinding> constants() {
        return constants;
    }

    public Map<String, MethodBinding<?>> methods() {
        return methods;
    }

    public void resolveReferences(Map<String, NativeClass> registeredClasses) {
        for (ConstructorBinding<?> constructor : constructors) {
            for (Parameter parameter : constructor.parameters()) {
                parameter.type().resolve(this, registeredClasses);
            }
        }
        for (PropertyBinding<?> property : properties.values()) {
            property.type().resolve(this, registeredClasses);
        }
        for (ConstantBinding constant : constants.values()) {
            constant.type().resolve(this, registeredClasses);
        }
        for (MethodBinding<?> method : methods.values()) {
            for (Parameter parameter : method.parameters()) {
                parameter.type().resolve(this, registeredClasses);
            }
            method.returnType().resolve(this, registeredClasses);
        }
        this.resolvedTypes = Map.copyOf(registeredClasses);
    }

    public TVType.ResolvedType resolveType(TVType type) {
        if (resolvedTypes == null) {
            throw new IllegalStateException("Native class '" + scriptName + "' has not been resolved in an environment builder.");
        }
        return type.resolve(this, resolvedTypes);
    }

    public static final class Builder<T> {
        private final String scriptName;
        private final Class<T> javaClass;
        private final List<ConstructorBinding<?>> constructors = new ArrayList<>();
        private final Map<String, PropertyBinding<?>> properties = new LinkedHashMap<>();
        private final Map<String, ConstantBinding> constants = new LinkedHashMap<>();
        private final Map<String, MethodBinding<?>> methods = new LinkedHashMap<>();

        private Builder(String scriptName, Class<T> javaClass) {
            if (scriptName == null || scriptName.isBlank()) {
                throw new IllegalArgumentException("Native class script name cannot be blank.");
            }
            if (javaClass == null) {
                throw new IllegalArgumentException("Java class cannot be null.");
            }
            this.scriptName = scriptName;
            this.javaClass = javaClass;
        }

        public Builder<T> constructor(List<Parameter> parameters, NativeConstructor<T> constructor) {
            if (constructor == null) {
                throw new IllegalArgumentException("Constructor callback cannot be null.");
            }
            constructors.add(new ConstructorBinding<>(parameters == null ? List.of() : parameters, constructor, null));
            return this;
        }

        /** Exposes the constructor with this many parameters. They're named here, as Java doesn't keep the names */
        public Builder<T> constructor(String... parameters) {
            Constructor<?> constructor = only(Arrays.stream(javaClass.getConstructors()).filter(other -> other.getParameterCount() == parameters.length), "constructor", parameters);
            return constructor(List.of(constructor.getParameterTypes()), parameters);
        }

        /** For when several constructors have the same number of parameters */
        public Builder<T> constructor(List<Class<?>> types, String... parameters) {
            Constructor<?> constructor = find(() -> javaClass.getConstructor(types.toArray(Class[]::new)), "constructor", types);
            constructors.add(new ConstructorBinding<>(named(constructor, parameters), arguments -> javaClass.cast(call(() -> constructor.newInstance(NativeCalls.arguments(constructor, parameters, arguments)))), constructor));
            return this;
        }

        /** Exposes the public method with this name and number of parameters. A static one is used through the class in scripts */
        public Builder<T> method(String name, String... parameters) {
            Method method = only(Arrays.stream(javaClass.getMethods()).filter(other -> other.getName().equals(name) && other.getParameterCount() == parameters.length && !other.isBridge()),
                    "method '" + name + "'", parameters);
            return method(name, List.of(method.getParameterTypes()), parameters);
        }

        /** For when several methods have the same name and number of parameters. Scripts can only have one per name */
        public Builder<T> method(String name, List<Class<?>> types, String... parameters) {
            Method method = find(() -> javaClass.getMethod(name, types.toArray(Class[]::new)), "method '" + name + "'", types);
            TVType returnType = TVType.of(method.getReturnType());
            if (methods.putIfAbsent(name, new MethodBinding<>(name, named(method, parameters), returnType, (self, arguments) -> call(() -> method.invoke(self, NativeCalls.arguments(method, parameters, arguments))), method)) != null) {
                throw new IllegalArgumentException(javaClass.getSimpleName() + "." + name + " is already exposed. Scripts can't tell overloads apart, so use the other builder methods to give one another name.");
            }
            return this;
        }

        /** Exposes a public field, or a getter such as getName(), isName() or name(). Read-only without a setName(...) or if the field is final */
        public Builder<T> property(String name) {
            String capitalized = Character.toUpperCase(name.charAt(0)) + name.substring(1);
            Field field = Arrays.stream(javaClass.getFields()).filter(other -> other.getName().equals(name) && !Modifier.isStatic(other.getModifiers())).findFirst().orElse(null);
            Method getter = Stream.of("get" + capitalized, "is" + capitalized, name).flatMap(getterName -> Arrays.stream(javaClass.getMethods())
                    .filter(other -> other.getName().equals(getterName) && other.getParameterCount() == 0 && !other.isBridge() && !Modifier.isStatic(other.getModifiers()))).findFirst().orElse(null);
            if (field == null && getter == null) throw new IllegalArgumentException(javaClass.getSimpleName() + " has no public field or getter for '" + name + "'.");
            Class<?> type = getter != null ? getter.getReturnType() : field.getType();
            Method setter = Arrays.stream(javaClass.getMethods()).filter(other -> other.getName().equals("set" + capitalized) && other.getParameterCount() == 1 && other.getParameterTypes()[0] == type)
                    .findFirst().orElse(null);
            boolean isFieldWritable = field != null && !Modifier.isFinal(field.getModifiers()) && field.getType() == type;
            BiConsumer<T, Object> write = setter != null ? (self, value) -> call(() -> setter.invoke(self, NativeCalls.toJava(value, type)))
                    : !isFieldWritable ? null : (self, value) -> call(() -> { field.set(self, NativeCalls.toJava(value, type)); return null; });
            properties.put(name, new PropertyBinding<>(name, TVType.of(type), self -> call(() -> getter != null ? getter.invoke(self) : field.get(self)), write,
                    getter != null ? getter : field, setter != null ? setter : isFieldWritable ? field : null));
            return this;
        }

        /** Exposes a public static final field */
        public Builder<T> constant(String name) {
            Field field = find(() -> javaClass.getField(name), "constant '" + name + "'", List.of());
            if (!Modifier.isStatic(field.getModifiers()) || !Modifier.isFinal(field.getModifiers())) throw new IllegalArgumentException(javaClass.getSimpleName() + "." + name + " isn't static and final.");
            constants.put(name, new ConstantBinding(name, TVType.of(field.getType()), call(() -> field.get(null)), field));
            return this;
        }

        private <E extends Executable> E only(Stream<E> candidates, String what, String[] parameters) {
            List<E> found = candidates.toList();
            if (found.size() == 1) return found.getFirst();
            throw new IllegalArgumentException(javaClass.getSimpleName() + " has " + (found.isEmpty() ? "no public " : "several public ") + what + " with " + parameters.length + " parameter(s)."
                    + (found.isEmpty() ? "" : " Pass the parameter types before their names to choose one: " + found));
        }

        private <R> R find(Callable<R> lookup, String what, List<Class<?>> types) {
            try {
                return lookup.call();
            } catch (Exception e) {
                throw new IllegalArgumentException(javaClass.getSimpleName() + " has no public " + what + (types.isEmpty() ? "." : " with the types " + types + "."), e);
            }
        }

        private static <R> R call(Callable<R> action) {
            return NativeCalls.call(action);
        }

        private static List<Parameter> named(Executable executable, String[] names) {
            Class<?>[] types = executable.getParameterTypes();
            if (types.length != names.length) throw new IllegalArgumentException(executable + " needs " + types.length + " parameter name(s), but got " + names.length + ".");
            return IntStream.range(0, names.length).mapToObj(i -> param(names[i], TVType.of(types[i]))).toList();
        }

        public <V> Builder<T> property(String name, TVType type, Function<T, V> getter, BiConsumer<T, V> setter) {
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("Property name cannot be blank.");
            }
            if (type == null || getter == null || setter == null) {
                throw new IllegalArgumentException("Property type/getter/setter cannot be null.");
            }
            properties.put(name, new PropertyBinding<>(name, type, getter, setter, null, null));
            return this;
        }

        public <V> Builder<T> constant(String name, TVType type, V value) {
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("Constant name cannot be blank.");
            }
            if (type == null) {
                throw new IllegalArgumentException("Constant type cannot be null.");
            }
            constants.put(name, new ConstantBinding(name, type, value, null));
            return this;
        }

        public Builder<T> method(String name, List<Parameter> parameters, TVType returnType, NativeMethod<T> method) {
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("Method name cannot be blank.");
            }
            if (returnType == null || method == null) {
                throw new IllegalArgumentException("Method return type and callback cannot be null.");
            }
            methods.put(name, new MethodBinding<>(name, parameters == null ? List.of() : parameters, returnType, method, null));
            return this;
        }

        public NativeClass build() {
            return new NativeClass(scriptName, javaClass, constructors, properties, constants, methods);
        }
    }
}