package com.terminalvelocitycabbage.tvscript.compilation;

import java.util.ArrayList;
import java.util.List;

/**
 * Collects lines of Java, and which line of the script each one is for.
 */
final class JavaWriter {

    private static final char LINE_MARK = '\u0001'; // before each line of an expression that has several, such as an inline function

    private final List<String> lines = new ArrayList<>();
    private final List<Integer> scriptLines = new ArrayList<>();
    private int indentation;
    private int scriptLine;

    JavaWriter(int scriptLine) {
        this.scriptLine = scriptLine;
    }

    void at(int scriptLine) {
        if (scriptLine > 0) this.scriptLine = scriptLine;
    }

    int scriptLine() {
        return scriptLine;
    }

    void line(String text) {
        for (String part : text.split("\n", -1)) {
            int mark = part.indexOf(LINE_MARK);
            lines.add("    ".repeat(indentation) + part.substring(mark + 1));
            scriptLines.add(mark == -1 ? scriptLine : Integer.parseInt(part.substring(0, mark)));
        }
    }

    void open(String header) {
        line(header.isEmpty() ? "{" : header + " {");
        indentation++;
    }

    void close(String end) {
        indentation--;
        line("}" + end);
    }

    void close() {
        close("");
    }

    /** } else { and the like */
    void next(String header) {
        indentation--;
        line("} " + header + " {");
        indentation++;
    }

    /** All lines, to put into an expression. Only the ones after the first are marked, as that one continues a line */
    String asExpression() {
        StringBuilder text = new StringBuilder(lines.getFirst());
        for (int i = 1; i < lines.size(); i++) text.append('\n').append(scriptLines.get(i)).append(LINE_MARK).append(lines.get(i));
        return text.toString();
    }


    String source() {
        return String.join("\n", lines) + "\n";
    }

    /** The script line for each line of Java, of which the first is at index 0 */
    int[] scriptLines() {
        return scriptLines.stream().mapToInt(Integer::intValue).toArray();
    }
}
