package com.terminalvelocitycabbage.tvscript.execution;

import com.terminalvelocitycabbage.tvscript.ast.Statement.ImportStatement;
import com.terminalvelocitycabbage.tvscript.ast.Statement.ImportStatement.ImportItem;
import com.terminalvelocitycabbage.tvscript.util.AstUtils;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What a script defines and imports. Definitions only run once they're used, so that their order doesn't matter, also between scripts.
 */
final class ScriptEnvironment extends Environment {

    final String id;
    private final Map<String, ScriptEnvironment> scripts; // every script by its id, including this one
    private final Map<String, Runnable> unused = new HashMap<>();
    private final Map<String, String> aliases = new HashMap<>(); // import net as network

    ScriptEnvironment(String id, Environment globals, Map<String, ScriptEnvironment> scripts) {
        super(globals);
        this.id = id;
        this.scripts = scripts;
    }

    @Override
    ScriptEnvironment script() {
        return this;
    }

    void defineLate(String name, Runnable definition) {
        unused.put(name, definition);
    }

    // The same rules as Definitions.resolveImports, which reports imports of things that don't exist
    void addImport(ImportStatement stmt) {
        String path = stmt.module().lexeme();
        int lastDot = path.lastIndexOf('.');
        for (ImportItem item : stmt.items()) {
            link(item.alias() != null ? item.alias().lexeme() : item.name().lexeme(), path + "." + item.name().lexeme());
        }
        if (stmt.items().isEmpty()) {
            String alias = stmt.alias() != null ? stmt.alias().lexeme() : path.substring(lastDot + 1);
            aliases.put(alias, path);
            if (lastDot != -1) link(alias, path);
        }
    }

    // Shares the variable instead of copying its value, so that changes to it are seen by both scripts
    private void link(String alias, String fullName) {
        for (boolean isEvent : List.of(false, true)) {
            String key = isEvent ? AstUtils.eventKey(alias) : alias;
            defineLate(key, () -> {
                VariableInfo info = findQualified(isEvent ? AstUtils.eventKey(fullName) : fullName);
                if (info != null) define(key, info);
            });
        }
    }

    @Override
    VariableInfo find(String name) {
        if (name.contains(".")) {
            int dot = name.indexOf('.');
            return findQualified(aliases.getOrDefault(name.substring(0, dot), name.substring(0, dot)) + name.substring(dot));
        }
        Runnable definition = unused.remove(name);
        if (definition != null) definition.run();
        return super.find(name);
    }

    private VariableInfo findQualified(String fullName) {
        int lastDot = fullName.lastIndexOf('.');
        ScriptEnvironment script = scripts.get(fullName.substring(0, lastDot));
        return script == null ? null : script.find(fullName.substring(lastDot + 1));
    }
}
