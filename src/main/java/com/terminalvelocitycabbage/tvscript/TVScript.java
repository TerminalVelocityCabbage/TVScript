package com.terminalvelocitycabbage.tvscript;

import com.terminalvelocitycabbage.tvscript.analysis.Definitions;
import com.terminalvelocitycabbage.tvscript.analysis.TypeChecker;
import com.terminalvelocitycabbage.tvscript.ast.Statement;
import com.terminalvelocitycabbage.tvscript.ast.Statement.ImportStatement;
import com.terminalvelocitycabbage.tvscript.ast.VisibleElement;
import com.terminalvelocitycabbage.tvscript.errors.CompileError;
import com.terminalvelocitycabbage.tvscript.errors.DefaultDiagnosticReporter;
import com.terminalvelocitycabbage.tvscript.errors.DiagnosticReporter;
import com.terminalvelocitycabbage.tvscript.errors.RuntimeError;
import com.terminalvelocitycabbage.tvscript.execution.Interpreter;
import com.terminalvelocitycabbage.tvscript.parsing.Parser;
import com.terminalvelocitycabbage.tvscript.parsing.Scanner;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Main entry point for the TVScript language.
 */
public class TVScript {

    private static final DiagnosticReporter globalReporter = new DefaultDiagnosticReporter();
    public static boolean hadError = false;
    public static boolean hadRuntimeError = false;

    private final DiagnosticReporter reporter;
    private final Interpreter interpreter;

    public TVScript() {
        this(new DefaultDiagnosticReporter());
    }

    public TVScript(DiagnosticReporter reporter) {
        this.reporter = reporter;
        this.interpreter = new Interpreter(reporter);
    }

    public TVScript(Interpreter interpreter) {
        this.interpreter = interpreter;
        this.reporter = interpreter.getReporter();
    }

    public static void main(String[] args) throws IOException {
        TVScript tvScript = new TVScript();
        if (args.length > 1) {
            System.out.println("Usage: tvscript [script]");
            System.exit(64);
        } else if (args.length == 1) {
            tvScript.runFile(args[0]);
        } else {
            tvScript.runPrompt();
        }
    }

    public void runFile(String path) throws IOException {
        byte[] bytes = Files.readAllBytes(Paths.get(path));
        try {
            runScript(new String(bytes, Charset.defaultCharset()));
        } catch (CompileError error) {
            System.exit(65);
        } catch (RuntimeError error) {
            System.exit(70);
        }

        if (reporter.hasError()) System.exit(65);
        if (reporter.hasRuntimeError()) System.exit(70);
    }

    public void runPrompt() throws IOException {
        InputStreamReader input = new InputStreamReader(System.in);
        BufferedReader reader = new BufferedReader(input);
        List<Statement> previous = new ArrayList<>(); // what earlier lines defined and imported, for the checker

        for (;;) {
            System.out.print("> ");
            String line = reader.readLine();
            if (line == null) break;
            try {
                List<Statement> statements = parse(line);
                List<Statement> all = new ArrayList<>(previous);
                all.addAll(statements);
                TypeChecker typeChecker = newTypeChecker();
                typeChecker.check(all);
                throwFirstError();
                interpreter.addTypes(typeChecker);
                interpreter.interpret(statements);
                statements.stream().filter(statement -> statement instanceof VisibleElement || statement instanceof ImportStatement).forEach(previous::add);
            } catch (CompileError | RuntimeError error) {
                // Already reported.
            }
            reporter.reset();
        }
    }

    public void runScript(String source) {
        runScripts(List.of(new Script("default", "default", source)));
    }

    /** A script, where it is and the mod it's from, such as modules/outergrowth/scripts/trees/conifers.tvs and outergrowth */
    public record Script(String path, String module, String source) {}

    /** Runs scripts that can use each other in any order. Each of them is loaded in the order given */
    public void runScripts(List<Script> scripts) {
        TypeChecker typeChecker = check(scripts);
        interpreter.addTypes(typeChecker);
        for (Definitions.Script script : typeChecker.scripts()) interpreter.declare(script.statements, script.path);
        for (Definitions.Script script : typeChecker.scripts()) interpreter.interpret(script.statements, script.path);
    }

    /** Parses and checks scripts without running them. Throws the first error */
    public TypeChecker check(List<Script> scripts) {
        reporter.reset(); // errors of an earlier run
        List<List<Statement>> parsed = scripts.stream().map(script -> {
            reporter.startScript(script.path());
            return parse(script.source());
        }).toList();

        TypeChecker typeChecker = newTypeChecker();
        for (int i = 0; i < scripts.size(); i++) {
            reporter.startScript(scripts.get(i).path());
            typeChecker.registerDefinitions(parsed.get(i), scripts.get(i).path(), scripts.get(i).module());
        }
        for (int i = 0; i < scripts.size(); i++) {
            reporter.startScript(scripts.get(i).path());
            typeChecker.check(parsed.get(i), scripts.get(i).path(), scripts.get(i).module());
        }
        throwFirstError();
        return typeChecker;
    }

    private List<Statement> parse(String source) {
        List<Statement> statements = new Parser(new Scanner(source, reporter).scanTokens(), reporter).parseStatements();
        throwFirstError();
        return statements;
    }

    private TypeChecker newTypeChecker() {
        return new TypeChecker(interpreter.getNativeFunctions(), interpreter.getEnvironment().getNativeClasses(), reporter);
    }

    private void throwFirstError() {
        if (reporter.hasError() && reporter.getFirstCompileError() != null) throw reporter.getFirstCompileError();
    }

    /**
     * Convenience static method to run a script with a fresh interpreter.
     * Note: This does not share state and is for simple usage.
     */
    public static void run(String source) {
        TVScript tv = new TVScript();
        tv.runScript(source);
        hadError = tv.getReporter().hasError();
        hadRuntimeError = tv.getReporter().hasRuntimeError();
    }

    /**
     * Convenience static method to run a script with a specific interpreter.
     */
    public static void run(String source, Interpreter interpreter) {
        TVScript tv = new TVScript(interpreter);
        tv.runScript(source);
        hadError = tv.getReporter().hasError();
        hadRuntimeError = tv.getReporter().hasRuntimeError();
    }

    public Interpreter getInterpreter() {
        return interpreter;
    }

    public DiagnosticReporter getReporter() {
        return reporter;
    }
}
