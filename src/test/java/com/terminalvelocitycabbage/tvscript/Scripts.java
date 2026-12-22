package com.terminalvelocitycabbage.tvscript;

import com.terminalvelocitycabbage.tvevents.EventBus;
import com.terminalvelocitycabbage.tvscript.TVScript.Script;
import com.terminalvelocitycabbage.tvscript.compilation.ScriptCompiler;
import com.terminalvelocitycabbage.tvscript.errors.CompileError;
import com.terminalvelocitycabbage.tvscript.execution.Interpreter;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Runs the scripts of tests both interpreted and compiled to Java, and fails if those don't do exactly the same */
final class Scripts {

    private Scripts() {}

    static void run(String source) {
        run(source, new Interpreter());
    }

    static void run(String source, Interpreter interpreter) {
        run(List.of(new Script("default", "default", source)), interpreter);
    }

    static void run(List<Script> scripts, Interpreter interpreter) {
        Result interpreted = capture(() -> new TVScript(interpreter).runScripts(scripts));
        System.out.print(interpreted.output);
        if (!(interpreted.error instanceof CompileError)) { // checking them is the same code for both
            Result compiled = capture(() -> new ScriptCompiler(interpreter.getEnvironment()).compile(scripts).load(interpreter.getEnvironment(), new EventBus()));
            if (compiled.error != null && interpreted.error == null) throw new AssertionError("Only fails when compiled: " + compiled.error, compiled.error);
            assertEquals(describe(interpreted), describe(compiled), "Compiled scripts should do the same as interpreted ones");
        }
        if (interpreted.error != null) throw interpreted.error;
    }

    private record Result(String output, RuntimeException error) {}

    private static String describe(Result result) {
        return result.output + (result.error == null ? "" : result.error.getClass().getSimpleName() + ": " + result.error.getMessage());
    }

    private static Result capture(Runnable script) {
        PrintStream original = System.out;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        System.setOut(new PrintStream(output));
        try {
            script.run();
            return new Result(output.toString(), null);
        } catch (RuntimeException error) {
            return new Result(output.toString(), error);
        } finally {
            System.setOut(original);
        }
    }
}
