package com.terminalvelocitycabbage.tvscript.runtime;

/**
 * A function stored in a variable by a compiled script. Each one overrides the call with its number of parameters. Arguments and
 * results are boxed, as the function a variable holds isn't known until the script runs.
 */
public abstract class ScriptFunction {

    /** Passed for an argument that was left out, so that the function uses its default */
    public static final Object MISSING = new Object();
    public static final int MAX_PARAMETERS = 6;

    private final String parameters;
    private final String returns;
    private final String name;

    /** The parameters and return type as written in a function type, and the name or null for an inline function */
    protected ScriptFunction(String parameters, String returns, String name) {
        this.parameters = parameters;
        this.returns = returns;
        this.name = name;
    }

    public Object call() { throw wrongArguments(); }
    public Object call(Object a) { throw wrongArguments(); }
    public Object call(Object a, Object b) { throw wrongArguments(); }
    public Object call(Object a, Object b, Object c) { throw wrongArguments(); }
    public Object call(Object a, Object b, Object c, Object d) { throw wrongArguments(); }
    public Object call(Object a, Object b, Object c, Object d, Object e) { throw wrongArguments(); }
    public Object call(Object a, Object b, Object c, Object d, Object e, Object f) { throw wrongArguments(); }

    private IllegalStateException wrongArguments() {
        return new IllegalStateException(this + " needs (" + parameters + ").");
    }

    // What it returns can be ignored, so -> none always fits
    boolean matches(String parameters, String returns) {
        return this.parameters.equals(parameters) && (returns.equals("none") || this.returns.equals(returns));
    }

    @Override
    public String toString() {
        return name == null ? "<function>" : "<function " + name + ">";
    }
}
