package com.terminalvelocitycabbage.tvscript.stdlib;

import com.terminalvelocitycabbage.tvscript.execution.TVScriptNativeFunction;
import com.terminalvelocitycabbage.tvscript.parsing.TokenType;

import java.util.Collection;
import java.util.List;


import static com.terminalvelocitycabbage.tvscript.execution.TVScriptNativeFunction.Parameter;

public class NativeFunctions {

    public static final TVScriptNativeFunction CLOCK = new TVScriptNativeFunction(
            "clock",
            List.of(),
            TokenType.TYPE_DECIMAL,
            args -> (double) System.currentTimeMillis()
    );

    public static final TVScriptNativeFunction ABS = new TVScriptNativeFunction(
            "abs",
            List.of(new Parameter("n", TokenType.TYPE_DECIMAL)),
            TokenType.TYPE_DECIMAL,
            args -> Math.abs((double) args.get("n"))
    );

    private static final List<TVScriptNativeFunction> FUNCTIONS = List.of(
            CLOCK,
            ABS
    );

    public static Collection<TVScriptNativeFunction> getAll() {
        return FUNCTIONS;
    }
}
