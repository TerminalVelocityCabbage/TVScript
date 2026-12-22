package com.terminalvelocitycabbage.tvscript.compilation;

import com.terminalvelocitycabbage.tvscript.TVScript;
import com.terminalvelocitycabbage.tvscript.analysis.Definitions.Script;
import com.terminalvelocitycabbage.tvscript.analysis.TypeChecker;
import com.terminalvelocitycabbage.tvscript.errors.CompileError;
import com.terminalvelocitycabbage.tvscript.errors.DefaultDiagnosticReporter;
import com.terminalvelocitycabbage.tvscript.errors.DiagnosticReporter;
import com.terminalvelocitycabbage.tvscript.execution.Environment;
import com.terminalvelocitycabbage.tvscript.execution.Interpreter;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.attribute.SourceFileAttribute;
import java.lang.classfile.instruction.LineNumber;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Compiles scripts to Java classes, by writing them as Java and giving that to the Java compiler. Needs a JDK, so this is for when a mod is
 * built. Running the result only needs ScriptRuntime.
 */
public final class ScriptCompiler {

    private final Environment globals;
    private final DiagnosticReporter reporter;

    public ScriptCompiler(Environment globals) {
        this(globals, new DefaultDiagnosticReporter());
    }

    public ScriptCompiler(Environment globals, DiagnosticReporter reporter) {
        this.globals = globals;
        this.reporter = reporter;
    }

    /**
     * Compiles the scripts of a mod, for build tools. The arguments are the namespace of the mod, the folder its scripts are in, the folder
     * for the classes, and optionally the name of a class that implements Supplier of Environment with everything exposed to scripts
     */
    public static void main(String[] args) throws IOException, ReflectiveOperationException {
        Environment globals = args.length < 4 ? new Environment() : (Environment) ((Supplier<?>) Class.forName(args[3]).getConstructor().newInstance()).get();
        Path folder = Path.of(args[1]);
        List<TVScript.Script> scripts = new ArrayList<>();
        try (Stream<Path> files = Files.walk(folder)) {
            for (Path file : files.filter(file -> file.toString().endsWith(".tvs")).sorted().toList()) {
                scripts.add(new TVScript.Script(args[0] + "/" + folder.relativize(file).toString().replace('\\', '/'), args[0], Files.readString(file)));
            }
        }
        try {
            new ScriptCompiler(globals).compile(scripts).write(Path.of(args[2]));
        } catch (CompileError error) {
            System.exit(65); // already reported
        }
    }

    /** Compiles scripts that can use each other. They're loaded in the order given */
    public CompiledScripts compile(List<TVScript.Script> scripts) {
        TypeChecker checker = new TVScript(new Interpreter(globals, reporter)).check(scripts);
        Names names = new Names(checker, globals.getNativeClasses());
        List<Source> sources = new ArrayList<>();
        for (Script script : checker.scripts()) {
            reporter.startScript(script.path);
            try {
                sources.add(new Source(names.fullClassOf(script), script.path, new ScriptGenerator(checker, names, script).generate()));
            } catch (CompileError error) {
                reporter.compileError(error);
                throw error;
            }
        }
        Map<String, String> java = new LinkedHashMap<>();
        for (Source source : sources) {
            if (java.put(source.className, source.java.source()) != null) throw new IllegalArgumentException("Several scripts would be the class " + source.className + ". Rename one of them.");
        }
        return new CompiledScripts(java, toClasses(sources), List.copyOf(java.keySet()));
    }

    private static final class Source extends SimpleJavaFileObject {
        final String className;
        final String path;
        final JavaWriter java;

        Source(String className, String path, JavaWriter java) {
            super(URI.create("script:///" + className.replace('.', '/') + ".java"), Kind.SOURCE);
            this.className = className;
            this.path = path;
            this.java = java;
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return java.source();
        }
    }

    private static final class Output extends SimpleJavaFileObject {
        final Source source;
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        Output(String className, Source source) {
            super(URI.create("script:///" + className.replace('.', '/') + ".class"), Kind.CLASS);
            this.source = source;
        }

        @Override
        public OutputStream openOutputStream() {
            return bytes;
        }
    }

    private static Map<String, byte[]> toClasses(List<Source> sources) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) throw new IllegalStateException("Compiling scripts needs a JDK, but this Java can only run programs.");
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        Map<String, Output> outputs = new LinkedHashMap<>();
        StandardJavaFileManager standard = compiler.getStandardFileManager(diagnostics, null, null);
        JavaFileManager files = new ForwardingJavaFileManager<JavaFileManager>(standard) {
            @Override
            public JavaFileObject getJavaFileForOutput(Location location, String className, JavaFileObject.Kind kind, FileObject sibling) {
                return outputs.computeIfAbsent(className, name -> new Output(name, (Source) sibling));
            }
        };
        List<String> options = List.of("-g", "-proc:none", "-nowarn", "-classpath", System.getProperty("java.class.path"));
        if (!compiler.getTask(null, files, diagnostics, options, null, sources).call()) {
            String errors = diagnostics.getDiagnostics().stream().filter(diagnostic -> diagnostic.getKind() == Diagnostic.Kind.ERROR).map(ScriptCompiler::describe).collect(Collectors.joining("\n"));
            throw new IllegalStateException("TVScript wrote Java that doesn't compile. This is a bug in TVScript and not in the script:\n" + errors);
        }
        ClassHierarchyResolver resolver = ClassHierarchyResolver.ofResourceParsing(type -> {
            String name = type.packageName().isEmpty() ? type.displayName() : type.packageName() + "." + type.displayName();
            return outputs.containsKey(name) ? new ByteArrayInputStream(outputs.get(name).bytes.toByteArray()) : resource(name);
        }).orElse(ClassHierarchyResolver.defaultResolver());
        Map<String, byte[]> classes = new LinkedHashMap<>();
        outputs.forEach((name, output) -> classes.put(name, withScriptLines(output, resolver)));
        return classes;
    }

    private static InputStream resource(String className) {
        return ScriptCompiler.class.getClassLoader().getResourceAsStream(className.replace('.', '/') + ".class");
    }

    private static String describe(Diagnostic<? extends JavaFileObject> diagnostic) {
        if (!(diagnostic.getSource() instanceof Source source)) return diagnostic.getMessage(null);
        int line = (int) diagnostic.getLineNumber();
        return source.path + ":" + source.java.scriptLines()[line - 1] + ": " + diagnostic.getMessage(null) + "\n    " + source.java.source().split("\n")[line - 1].strip();
    }

    /** Makes errors and debuggers show the lines of the script instead of the ones of the Java nobody sees */
    private static byte[] withScriptLines(Output output, ClassHierarchyResolver resolver) {
        int[] scriptLines = output.source.java.scriptLines();
        ClassFile classFile = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassTransform lines = ClassTransform.transformingMethodBodies((builder, element) -> builder.with(element instanceof LineNumber line ? LineNumber.of(scriptLines[line.line() - 1]) : element));
        ClassTransform file = (builder, element) -> builder.with(element instanceof SourceFileAttribute ? SourceFileAttribute.of(output.source.path.replaceFirst("^.*[/\\\\]", "")) : element);
        return classFile.transformClass(classFile.parse(output.bytes.toByteArray()), lines.andThen(file));
    }
}
