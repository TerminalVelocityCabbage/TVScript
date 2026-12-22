package com.terminalvelocitycabbage.tvscript.compilation;

import com.terminalvelocitycabbage.tvevents.EventBus;
import com.terminalvelocitycabbage.tvscript.execution.Environment;
import com.terminalvelocitycabbage.tvscript.runtime.ScriptRuntime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Scripts as Java classes.
 *
 * @param sources The Java that was written for each script, by class name
 * @param classes The compiled classes, by name
 * @param scripts The names of the classes the scripts are, in the order to load them
 */
public record CompiledScripts(Map<String, String> sources, Map<String, byte[]> classes, List<String> scripts) {

    /** Writes the classes to a folder, to be put in a jar */
    public void write(Path folder) throws IOException {
        Map<String, String> files = new HashMap<>();
        for (Map.Entry<String, byte[]> entry : classes.entrySet()) {
            // Windows and Mac would write these to the same file
            String other = files.put(entry.getKey().toLowerCase(), entry.getKey());
            if (other != null) throw new IllegalArgumentException("The names " + other + " and " + entry.getKey() + " only differ in upper and lower case. Rename one of them.");
            Path file = folder.resolve(entry.getKey().replace('.', '/') + ".class");
            Files.createDirectories(file.getParent());
            Files.write(file, entry.getValue());
        }
    }

    /** Runs the scripts without writing them to a file first. The globals have to be the ones they were compiled with */
    public void load(Environment globals, EventBus events) {
        ScriptRuntime.setGlobals(globals);
        ClassLoader loader = new Loader(classes, CompiledScripts.class.getClassLoader());
        List<Class<?>> loaded = new ArrayList<>();
        for (String script : scripts) {
            try {
                loaded.add(loader.loadClass(script));
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
            }
        }
        ScriptRuntime.load(events, loaded);
    }

    private static final class Loader extends ClassLoader {
        private final Map<String, byte[]> classes;

        Loader(Map<String, byte[]> classes, ClassLoader parent) {
            super(parent);
            this.classes = classes;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] bytes = classes.get(name);
            if (bytes == null) throw new ClassNotFoundException(name);
            return defineClass(name, bytes, 0, bytes.length);
        }
    }
}
