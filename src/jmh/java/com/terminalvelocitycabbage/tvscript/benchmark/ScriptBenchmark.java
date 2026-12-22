package com.terminalvelocitycabbage.tvscript.benchmark;

import com.terminalvelocitycabbage.tvevents.EventBus;
import com.terminalvelocitycabbage.tvscript.TVScript;
import com.terminalvelocitycabbage.tvscript.compilation.ScriptCompiler;
import com.terminalvelocitycabbage.tvscript.execution.Environment;
import com.terminalvelocitycabbage.tvscript.execution.Interpreter;
import com.terminalvelocitycabbage.tvscript.execution.NativeClass;
import com.terminalvelocitycabbage.tvscript.execution.TVEventsEventSystem;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** How long scripts take interpreted and compiled, next to the same thing written in Java */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
public class ScriptBenchmark {

    @Param
    public Workload workload;

    private final EventBus interpreted = new EventBus();
    private final EventBus compiled = new EventBus();

    @Setup
    public void load() throws IOException {
        Environment globals = new Environment.GlobalBuilder()
                .withClass(NativeClass.expose(Run.class).property("size").property("result").build())
                .withClass(NativeClass.expose(Vector.class).constructor("x", "y").property("x").property("y").method("plus", "other").build())
                .build();
        String path = workload.name().toLowerCase() + ".tvs";
        TVScript.Script script;
        try (InputStream file = ScriptBenchmark.class.getResourceAsStream("/benchmarks/" + path)) {
            script = new TVScript.Script(path, "benchmarks", new String(file.readAllBytes(), StandardCharsets.UTF_8));
        }
        new TVScript(new Interpreter(globals, new TVEventsEventSystem(interpreted))).runScripts(List.of(script));
        new ScriptCompiler(globals).compile(List.of(script)).load(globals, compiled);

        // comparing the times only makes sense if all of them do the same
        double expected = java();
        if (interpreted() != expected || compiled() != expected) {
            throw new IllegalStateException(workload + " should be " + expected + ", but is " + interpreted() + " interpreted and " + compiled() + " compiled.");
        }
    }

    private double run(EventBus events) {
        Run run = new Run(workload.size);
        events.publish(run).now().join();
        return run.result;
    }

    @Benchmark
    public double interpreted() {
        return run(interpreted);
    }

    @Benchmark
    public double compiled() {
        return run(compiled);
    }

    @Benchmark
    public double java() {
        return workload.java.applyAsDouble(workload.size);
    }
}
