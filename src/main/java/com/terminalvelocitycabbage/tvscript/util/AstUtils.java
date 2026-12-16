package com.terminalvelocitycabbage.tvscript.util;

import com.terminalvelocitycabbage.tvscript.ast.Expression;
import com.terminalvelocitycabbage.tvscript.ast.Expression.*;
import com.terminalvelocitycabbage.tvscript.ast.Statement;
import com.terminalvelocitycabbage.tvscript.ast.Statement.BlockStatement;
import com.terminalvelocitycabbage.tvscript.ast.Statement.EventStatement;
import com.terminalvelocitycabbage.tvscript.ast.Statement.ExpressionStatement;
import com.terminalvelocitycabbage.tvscript.ast.VisibleElement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class AstUtils {

    public static String flattenQualifiedName(Expression expr) {
        if (expr instanceof VariableExpression varExpr) {
            return varExpr.name().lexeme();
        } else if (expr instanceof GetExpression getExpr) {
            String objectName = flattenQualifiedName(getExpr.object());
            if (objectName == null) return null;
            return objectName + "." + getExpr.name().lexeme();
        }
        return null;
    }

    public static List<String> splitTopLevel(String value, char separator) {
        List<String> parts = new ArrayList<>();
        StringBuilder currentPart = new StringBuilder();
        int depth = 0;

        for (int i = 0; i < value.length(); i++) {
            char current = value.charAt(i);
            if (current == '<' || current == '[' || current == '(') {
                depth++;
            } else if (current == '>' && value.charAt(i - 1) != '-' || current == ']' || current == ')') { // not the > of ->
                depth--;
            }

            if (current == separator && depth == 0) {
                parts.add(currentPart.toString().trim());
                currentPart.setLength(0);
                continue;
            }

            currentPart.append(current);
        }

        if (!currentPart.isEmpty()) {
            parts.add(currentPart.toString().trim());
        }

        return parts;
    }

    /** The index of the ) after the parameters of a function type like (integer x) -> integer. The return type starts 5 further */
    public static int parametersEnd(String functionType) {
        int depth = 0;
        for (int i = 0; ; i++) {
            if (functionType.charAt(i) == '(') depth++;
            else if (functionType.charAt(i) == ')' && --depth == 0) return i;
        }
    }

    /** The super(...) call a constructor starts with, or null */
    public static CallExpression superConstructorCall(Statement constructorBody) {
        return constructorBody instanceof BlockStatement block && !block.statements().isEmpty()
                && block.statements().getFirst() instanceof ExpressionStatement statement && statement.expression() instanceof CallExpression call
                && call.callee() instanceof SuperExpression superExpression && superExpression.method().lexeme().equals("constructor") ? call : null;
    }

    /**
     * Gives arguments passed by position ("$0", "$1", ...) the name of the parameter they're for. Ones without a parameter, or whose
     * parameter was also passed by name, keep their key, so callers reject them as unexpected.
     */
    public static Map<String, Object> nameArguments(Map<String, Object> arguments, List<String> parameterNames) {
        Map<String, Object> named = new HashMap<>(arguments);
        for (int i = 0; i < parameterNames.size(); i++) {
            if (named.containsKey("$" + i) && !named.containsKey(parameterNames.get(i))) {
                named.put(parameterNames.get(i), named.remove("$" + i));
            }
        }
        return named;
    }

    /** How to name an argument key in an error */
    public static String describeArgument(String key) {
        return key.startsWith("$") ? "number " + (Integer.parseInt(key.substring(1)) + 1) : "'" + key + "'";
    }

    /** What a script is called in imports: modules/outergrowth/scripts/trees/conifers.tvs is outergrowth.trees.conifers */
    public static String getScriptIdentifier(String path) {
        if (path == null || path.equals("default")) return "default";
        String id = path;
        if (id.endsWith(".tvs")) id = id.substring(0, id.length() - 4);
        id = id.replace('\\', '/').replaceFirst("^(?:.*/)?modules/([^/]+)/scripts/", "$1/").replace('/', '.');
        while (id.startsWith(".")) id = id.substring(1);
        return id;
    }

    /** Events are named separately from everything else, see Definitions. Scripts can't write a name with a space */
    public static String eventKey(String name) {
        int afterScript = name.lastIndexOf('.') + 1;
        return name.substring(0, afterScript) + "event " + name.substring(afterScript);
    }

    public static String definitionKey(VisibleElement definition) {
        return definition instanceof EventStatement ? eventKey(definition.name().lexeme()) : definition.name().lexeme();
    }

    public static String getFolder(String path) {
        if (!path.contains("/") && !path.contains("\\")) return "";
        int lastIndex = Math.max(path.lastIndexOf("/"), path.lastIndexOf("\\"));
        return path.substring(0, lastIndex);
    }
}
