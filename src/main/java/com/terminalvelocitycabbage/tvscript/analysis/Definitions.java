package com.terminalvelocitycabbage.tvscript.analysis;

import com.terminalvelocitycabbage.tvscript.ast.Statement;
import com.terminalvelocitycabbage.tvscript.ast.Statement.EventStatement;
import com.terminalvelocitycabbage.tvscript.ast.Statement.ImportStatement;
import com.terminalvelocitycabbage.tvscript.ast.Statement.ImportStatement.ImportItem;
import com.terminalvelocitycabbage.tvscript.ast.VisibleElement;
import com.terminalvelocitycabbage.tvscript.errors.CompileError;
import com.terminalvelocitycabbage.tvscript.parsing.Token;
import com.terminalvelocitycabbage.tvscript.parsing.TokenType;
import com.terminalvelocitycabbage.tvscript.util.AstUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The top-level definitions of every script, and the names each script can use them by.
 */
public final class Definitions {

    /** A class, type, trait, constraint, event, function or variable. Not a record, as two scripts can contain the same code */
    public static final class Definition {
        public final Script script;
        public final VisibleElement statement;

        Definition(Script script, VisibleElement statement) {
            this.script = script;
            this.statement = statement;
        }

        public String name() {
            return statement.name().lexeme();
        }
    }

    public static final class Script {
        public final String id;
        public final String path;
        final String module;
        public final List<Statement> statements;
        public final Map<String, Definition> definitions = new LinkedHashMap<>();
        private final Map<String, Definition> imports = new HashMap<>();
        private final Map<String, String> aliases = new HashMap<>(); // import net as network
        private boolean hasImports;

        Script(String path, String module, List<Statement> statements) {
            this.id = AstUtils.getScriptIdentifier(path);
            this.path = path;
            this.module = module;
            this.statements = statements;
        }
    }

    final Map<String, Script> scripts = new LinkedHashMap<>();
    private final Consumer<CompileError> errors;

    Definitions(Consumer<CompileError> errors) {
        this.errors = errors;
    }

    Script add(String path, String module, List<Statement> statements) {
        Script script = new Script(path, module, statements);
        Script previous = scripts.get(script.id);
        if (previous != null && previous.statements == statements) return previous;
        scripts.put(script.id, script);
        for (Statement statement : statements) {
            if (!(statement instanceof VisibleElement element)) continue;
            Definition definition = new Definition(script, element);
            // events have names of their own, as a native event is named like the class it maps to
            if (script.definitions.putIfAbsent(AstUtils.definitionKey(element), definition) != null) {
                errors.accept(new CompileError(element.name(), "'" + definition.name() + "' is already defined in this script."));
            }
        }
        return script;
    }


    /** What a name, which can include the script, means in a script. Null if it's nothing */
    Definition find(Script from, String name) {
        int lastDot = name.lastIndexOf('.');
        if (lastDot != -1) return findIn(findScript(from, name.substring(0, lastDot)), name.substring(lastDot + 1));
        Definition own = from.definitions.get(name);
        resolveImports(from);
        return own != null ? own : from.imports.get(name);
    }

    Definition findEvent(Script from, String name) {
        return find(from, AstUtils.eventKey(name));
    }

    /** The script a qualifier like outergrowth.trees.conifers stands for, or null. It can start with an alias */
    Script findScript(Script from, String qualifier) {
        resolveImports(from);
        int dot = qualifier.indexOf('.');
        String first = dot == -1 ? qualifier : qualifier.substring(0, dot);
        return scripts.get(from.aliases.getOrDefault(first, first) + (dot == -1 ? "" : qualifier.substring(dot)));
    }

    private static Definition findIn(Script script, String name) {
        return script == null ? null : script.definitions.get(name);
    }

    // Imports are resolved when first needed, so that scripts can import each other in any order
    void resolveImports(Script script) {
        if (script.hasImports) return;
        script.hasImports = true;
        for (Statement statement : script.statements) {
            if (!(statement instanceof ImportStatement stmt)) continue;
            String path = stmt.module().lexeme();
            int lastDot = path.lastIndexOf('.');
            if (!stmt.items().isEmpty()) {
                for (ImportItem item : stmt.items()) {
                    if (!importDefinition(script, item.name(), path, item.name().lexeme(), item.alias())) reportMissing(item.name(), path + "." + item.name().lexeme());
                }
            } else if (lastDot == -1 || !importDefinition(script, stmt.module(), path.substring(0, lastDot), path.substring(lastDot + 1), stmt.alias())) {
                if (scripts.keySet().stream().noneMatch(id -> (id + ".").startsWith(path + "."))) reportMissing(stmt.module(), path);
                script.aliases.put(stmt.alias() != null ? stmt.alias().lexeme() : path.substring(lastDot + 1), path);
            }
        }
    }

    private void reportMissing(Token token, String name) {
        errors.accept(new CompileError(token, "Nothing named '" + name + "' to import."));
    }

    private boolean importDefinition(Script script, Token token, String scriptId, String name, Token alias) {
        List<Definition> found = new ArrayList<>();
        for (String key : List.of(name, AstUtils.eventKey(name))) {
            Definition definition = findIn(scripts.get(scriptId), key);
            if (definition != null) found.add(definition);
        }
        for (Definition definition : found) {
            checkAccess(script, token, definition);
            String importedName = alias != null ? alias.lexeme() : name;
            String key = definition.statement instanceof EventStatement ? AstUtils.eventKey(importedName) : importedName;
            Definition existing = script.definitions.getOrDefault(key, script.imports.get(key));
            if (existing != null && existing != definition) {
                errors.accept(new CompileError(token, "'" + importedName + "' already exists in this script. Use 'as' to import it by another name."));
            }
            script.imports.put(key, definition);
        }
        return !found.isEmpty();
    }

    void checkAccess(Script from, Token token, Definition definition) {
        TokenType visibility = definition.statement.visibility() == null ? TokenType.PRIVATE : definition.statement.visibility().type();
        if (!isVisible(from, definition.script, visibility)) {
            errors.accept(new CompileError(token, "Cannot access " + visibility.name().toLowerCase() + " '" + definition.name() + "' from here."
                    + (definition.statement.visibility() == null ? " Put 'public' before its definition to use it in other scripts." : "")));
        }
    }

    static boolean isVisible(Script from, Script to, TokenType visibility) {
        return from == to || switch (visibility) {
            case PUBLIC -> true;
            case PROTECTED -> AstUtils.getFolder(from.path).equals(AstUtils.getFolder(to.path));
            case MODULE -> from.module.equals(to.module);
            default -> false;
        };
    }
}
