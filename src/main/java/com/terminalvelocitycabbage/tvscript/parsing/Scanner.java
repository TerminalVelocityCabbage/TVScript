package com.terminalvelocitycabbage.tvscript.parsing;

import com.terminalvelocitycabbage.tvscript.TVScript;

import com.terminalvelocitycabbage.tvscript.errors.DefaultDiagnosticReporter;
import com.terminalvelocitycabbage.tvscript.errors.DiagnosticReporter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Stack;

public class Scanner {

    private final String source;
    private final DiagnosticReporter reporter;
    private final List<Token> tokens = new ArrayList<>();
    private int start = 0;
    private int current = 0;
    private int line = 1;

    private static final Map<String, TokenType> keywords;

    static {
        keywords = new HashMap<>();
        keywords.put("import", TokenType.IMPORT);
        keywords.put("main", TokenType.MAIN);
        keywords.put("public", TokenType.PUBLIC);
        keywords.put("private", TokenType.PRIVATE);
        keywords.put("protected", TokenType.PROTECTED);
        keywords.put("module", TokenType.MODULE);
        keywords.put("var", TokenType.VAR);
        keywords.put("const", TokenType.CONST);
        keywords.put("integer", TokenType.TYPE_INTEGER);
        keywords.put("decimal", TokenType.TYPE_DECIMAL);
        keywords.put("string", TokenType.TYPE_STRING);
        keywords.put("boolean", TokenType.TYPE_BOOLEAN);
        keywords.put("function", TokenType.FUNCTION);
        keywords.put("return", TokenType.RETURN);
        keywords.put("if", TokenType.IF);
        keywords.put("else", TokenType.ELSE);
        keywords.put("for", TokenType.FOR);
        keywords.put("while", TokenType.WHILE);
        keywords.put("match", TokenType.MATCH);
        keywords.put("default", TokenType.DEFAULT);
        keywords.put("constructor", TokenType.CONSTRUCTOR);
        keywords.put("break", TokenType.BREAK);
        keywords.put("continue", TokenType.CONTINUE);
        keywords.put("print", TokenType.PRINT);
        keywords.put("none", TokenType.NONE);
        keywords.put("class", TokenType.CLASS);
        keywords.put("new", TokenType.NEW);
        keywords.put("trait", TokenType.TRAIT);
        keywords.put("type", TokenType.TYPE);
        keywords.put("constraint", TokenType.CONSTRAINT);
        keywords.put("in", TokenType.IN);
        keywords.put("operator", TokenType.OPERATOR);
        keywords.put("this", TokenType.THIS);
        keywords.put("super", TokenType.SUPER);
        keywords.put("override", TokenType.OVERRIDE);
        keywords.put("is", TokenType.IS);
        keywords.put("has", TokenType.HAS);
        keywords.put("as", TokenType.AS);
        keywords.put("list", TokenType.LIST);
        keywords.put("set", TokenType.SET);
        keywords.put("map", TokenType.MAP);
        keywords.put("enum", TokenType.ENUM);
        keywords.put("event", TokenType.EVENT);
        keywords.put("on", TokenType.ON);
        keywords.put("dispatch", TokenType.DISPATCH);
        keywords.put("annotation", TokenType.ANNOTATION);
        keywords.put("throw", TokenType.THROW);
        keywords.put("throws", TokenType.THROWS);
        keywords.put("try", TokenType.TRY);
        keywords.put("catch", TokenType.CATCH);
        keywords.put("async", TokenType.ASYNC);
        keywords.put("await", TokenType.AWAIT);
        keywords.put("launch", TokenType.LAUNCH);
        keywords.put("all", TokenType.ALL);
        keywords.put("timeout", TokenType.TIMEOUT);
        keywords.put("pass", TokenType.PASS);
        keywords.put("native", TokenType.NATIVE);
        keywords.put("and", TokenType.AND);
        keywords.put("or", TokenType.OR);
        keywords.put("true", TokenType.TRUE);
        keywords.put("false", TokenType.FALSE);
        keywords.put("shared", TokenType.SHARED);
        keywords.put("bitand", TokenType.BITAND);
        keywords.put("bitor", TokenType.BITOR);
        keywords.put("bitxor", TokenType.BITXOR);
        keywords.put("shiftleft", TokenType.SHIFTLEFT);
        keywords.put("shiftright", TokenType.SHIFTRIGHT);
    }

    // A line ending in one of these continues on the next
    private static final Set<TokenType> CONTINUES_LINE = EnumSet.of(
            TokenType.PLUS, TokenType.MINUS, TokenType.STAR, TokenType.SLASH, TokenType.PERCENT,
            TokenType.EQUAL, TokenType.PLUS_EQUAL, TokenType.MINUS_EQUAL, TokenType.STAR_EQUAL, TokenType.SLASH_EQUAL, TokenType.PERCENT_EQUAL,
            TokenType.EQUAL_EQUAL, TokenType.BANG_EQUAL, TokenType.GREATER, TokenType.GREATER_EQUAL, TokenType.LESS, TokenType.LESS_EQUAL,
            TokenType.AND, TokenType.OR, TokenType.BITAND, TokenType.BITOR, TokenType.BITXOR, TokenType.SHIFTLEFT, TokenType.SHIFTRIGHT);

    private static final String ESCAPES = "nt\"\\{", ESCAPED = "\n\t\"\\{";

    private record Block(int indentLevel, int bracketDepth) {}
    private final Stack<Block> blocksInBrackets = new Stack<>(); // bodies of functions passed as arguments
    private int bracketDepth = 0;

    static boolean isKeyword(String text) {
        return keywords.containsKey(text);
    }

    private final Stack<Integer> indentLevels = new Stack<>();
    private boolean isAtLineStart = true;
    private int interpolationDepth = 0;
    private boolean isScanningTripleQuotedString = false;

    private char detectedIndentChar = '\0';

    public Scanner(String source) {
        this(source, new DefaultDiagnosticReporter());
    }

    public Scanner(String source, DiagnosticReporter reporter) {
        this.source = source;
        this.reporter = reporter;
        this.indentLevels.push(0);
    }

    public List<Token> scanTokens() {
        while (!isAtEnd()) {
            start = current;
            scanToken();
        }

        // Add final dedents
        while (indentLevels.peek() > 0) {
            tokens.add(new Token(TokenType.DEDENT, "", null, line));
            indentLevels.pop();
        }

        tokens.add(new Token(TokenType.EOF, "", null, line));
        return tokens;
    }

    private void scanToken() {
        if (isAtLineStart) {
            handleIndentation();
            start = current;
        }

        if (isAtEnd()) return;

        char c = advance();
        switch (c) {
            case '(': addToken(TokenType.LEFT_PAREN); bracketDepth++; break;
            case ')': addToken(TokenType.RIGHT_PAREN); if (bracketDepth > 0) bracketDepth--; break;
            case '{':
                addToken(TokenType.LEFT_BRACE);
                if (interpolationDepth > 0) interpolationDepth++;
                break;
            case '}':
                if (interpolationDepth > 0) {
                    interpolationDepth--;
                    if (interpolationDepth == 0) {
                        // We closed an interpolation block, continue scanning the string
                        addToken(TokenType.RIGHT_BRACE);
                        start = current;
                        scanString(false);
                        return;
                    }
                }
                addToken(TokenType.RIGHT_BRACE);
                break;
            case '[': addToken(TokenType.LEFT_BRACKET); bracketDepth++; break;
            case ']': addToken(TokenType.RIGHT_BRACKET); if (bracketDepth > 0) bracketDepth--; break;
            case ',': addToken(TokenType.COMMA); break;
            case '.':
                if (match('.')) {
                    addToken(match('<') ? TokenType.DOT_DOT_LESS : TokenType.DOT_DOT);
                } else {
                    addToken(TokenType.DOT);
                }
                break;
            case '-':
                if (match('-')) {
                    addToken(TokenType.MINUS_MINUS);
                } else if (match('=')) {
                    addToken(TokenType.MINUS_EQUAL);
                } else if (match('>')) {
                    addToken(TokenType.ARROW);
                } else {
                    addToken(TokenType.MINUS);
                }
                break;
            case '+':
                if (match('+')) {
                    addToken(TokenType.PLUS_PLUS);
                } else if (match('=')) {
                    addToken(TokenType.PLUS_EQUAL);
                } else {
                    addToken(TokenType.PLUS);
                }
                break;
            case ':': addToken(TokenType.COLON); break;
            case ';': addToken(TokenType.SEMICOLON); break;
            case '*':
                addToken(match('=') ? TokenType.STAR_EQUAL : TokenType.STAR);
                break;
            case '%':
                addToken(match('=') ? TokenType.PERCENT_EQUAL : TokenType.PERCENT);
                break;
            case '|':
                addToken(TokenType.PIPE);
                break;
            case '&':
                addToken(TokenType.AMPERSAND);
                break;
            case '~':
                addToken(TokenType.TILDE);
                break;
            case '?': addToken(TokenType.QUESTION); break;
            case '@': addToken(TokenType.AT); break;
            case '!':
                addToken(match('=') ? TokenType.BANG_EQUAL : TokenType.BANG);
                break;
            case '=':
                addToken(match('=') ? TokenType.EQUAL_EQUAL : TokenType.EQUAL);
                break;
            case '<':
                addToken(match('=') ? TokenType.LESS_EQUAL : TokenType.LESS);
                break;
            case '>':
                addToken(match('=') ? TokenType.GREATER_EQUAL : TokenType.GREATER);
                break;
            case '/':
                if (match('/')) {
                    if (match('/')) {
                        // Block comment ///
                        while (!isAtEnd()) {
                            if (peek() == '/' && peekNext() == '/' && peekNextNext() == '/') {
                                // Close block comment
                                advance(); advance(); advance();
                                break;
                            }
                            if (peek() == '\n') line++;
                            advance();
                        }
                    } else {
                        // Single line comment
                        while (peek() != '\n' && !isAtEnd()) advance();
                    }
                } else if (match('=')) {
                    addToken(TokenType.SLASH_EQUAL);
                } else {
                    addToken(TokenType.SLASH);
                }
                break;

            case ' ':
            case '\r':
            case '\t':
                // Ignore whitespace
                break;

            case '\n':
                if (!continuesLine()) {
                    // not for lines without code, so that a block can start with a comment
                    if (!tokens.isEmpty() && tokens.getLast().type() != TokenType.NEWLINE) addToken(TokenType.NEWLINE);
                    isAtLineStart = true;
                }
                line++;
                break;

            case '"':
                scanString(true);
                break;

            default:
                if (isDigit(c)) {
                    number();
                } else if (isAlpha(c)) {
                    identifier();
                } else {
                    reporter.error(line, "Unexpected character: " + c);
                }
                break;
        }
    }

    private boolean continuesLine() {
        TokenType last = tokens.isEmpty() ? null : tokens.get(tokens.size() - 1).type();
        if (bracketDepth > 0) {
            if (last != TokenType.COLON) return true;
            // a function passed as an argument has its body in lines of its own, up to where its indentation ends
            blocksInBrackets.push(new Block(indentLevels.size(), bracketDepth));
            bracketDepth = 0;
            return false;
        }
        if (last == TokenType.GREATER) {
            // closes the type arguments of a return type, get() -> Box<integer>, if the line opened them
            for (int i = tokens.size() - 1; i >= 0 && tokens.get(i).type() != TokenType.NEWLINE; i--) {
                if (tokens.get(i).type() == TokenType.LESS) return false;
            }
        }
        return last != null && CONTINUES_LINE.contains(last);
    }

    private void handleIndentation() {
        int spaces = 0;
        int tabs = 0;

        while (!isAtEnd() && (peek() == ' ' || peek() == '\t')) {
            char c = advance();
            if (c == ' ') spaces++;
            else tabs++;
        }

        // Skip empty lines or comment-only lines
        if (peek() == '\n' || (peek() == '/' && peekNext() == '/')) {
            isAtLineStart = true; // Wait for next line
            return;
        }

        // The first indented line decides between tabs and spaces. Any number of them starts a block, like in Python
        if (detectedIndentChar == '\0' && spaces + tabs > 0) detectedIndentChar = tabs > 0 ? '\t' : ' ';
        if (detectedIndentChar == '\t' ? spaces > 0 : tabs > 0) reporter.error(line, "Mixed tabs and spaces in indentation.");

        int currentIndent = spaces + tabs;
        if (currentIndent > indentLevels.peek()) {
            indentLevels.push(currentIndent);
            addToken(TokenType.INDENT);
        } else {
            while (currentIndent < indentLevels.peek()) {
                indentLevels.pop();
                addToken(TokenType.DEDENT);
            }
            if (currentIndent != indentLevels.peek()) reporter.error(line, "This line isn't indented like any of the blocks around it.");
            if (!blocksInBrackets.isEmpty() && indentLevels.size() <= blocksInBrackets.peek().indentLevel()) {
                bracketDepth = blocksInBrackets.pop().bracketDepth();
            }
        }
        isAtLineStart = false;
    }

    private void scanString(boolean isStartOfFullString) {
        if (isStartOfFullString) {
            if (peek() == '"' && peekNext() == '"') {
                advance(); advance();
                isScanningTripleQuotedString = true;
            } else {
                isScanningTripleQuotedString = false;
            }
        }

        while (!isAtEnd()) {
            if (peek() == '\\' && peekNext() != '\n') {
                advance();
                if (!isAtEnd()) advance();
                continue;
            }
            if (isScanningTripleQuotedString) {
                if (peek() == '"' && peekNext() == '"' && peekNextNext() == '"') {
                    advance(); advance(); advance();
                    addToken(TokenType.STRING, unescape(source.substring(start + (isStartOfFullString ? 3 : 0), current - 3)));
                    isScanningTripleQuotedString = false;
                    return;
                }
            } else {
                if (peek() == '"') {
                    advance();
                    addToken(TokenType.STRING, unescape(source.substring(start + (isStartOfFullString ? 1 : 0), current - 1)));
                    return;
                }
            }

            if (peek() == '{') {
                // String interpolation
                addToken(TokenType.STRING_PART, unescape(source.substring(start + (isStartOfFullString ? (isScanningTripleQuotedString ? 3 : 1) : 0), current)));
                start = current;
                advance(); // consume '{'
                addToken(TokenType.LEFT_BRACE);
                start = current;
                interpolationDepth = 1;
                return; // Return to main scan loop to handle expression
            }

            if (peek() == '\n') {
                if (!isScanningTripleQuotedString) {
                    reporter.error(line, "Unterminated string at line " + line);
                    return;
                }
                line++;
            }
            advance();
        }

        reporter.error(line, "Unterminated string at line " + line);
    }

    private String unescape(String text) {
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\') {
                int escape = i + 1 < text.length() ? ESCAPES.indexOf(text.charAt(++i)) : -1;
                if (escape == -1) {
                    reporter.error(line, "Unknown escape '\\" + text.charAt(i) + "'. Write '\\\\' for a backslash.");
                    continue;
                }
                c = ESCAPED.charAt(escape);
            }
            result.append(c);
        }
        return result.toString();
    }

    private void number() {
        while (isDigit(peek())) advance();

        // Look for a fractional part.
        if (peek() == '.' && isDigit(peekNext())) {
            // Consume the "."
            advance();

            while (isDigit(peek())) advance();
            addToken(TokenType.DECIMAL, Double.parseDouble(source.substring(start, current)));
        } else {
            try {
                addToken(TokenType.INTEGER, Long.parseLong(source.substring(start, current)));
            } catch (NumberFormatException e) {
                reporter.error(line, "Integer " + source.substring(start, current) + " is too large, the largest is " + Long.MAX_VALUE + ".");
            }
        }
    }

    private void identifier() {
        while (isAlphaNumeric(peek())) advance();

        String text = source.substring(start, current);
        TokenType type = keywords.get(text);
        if (type == null) type = TokenType.IDENTIFIER;
        addToken(type);
    }

    private boolean isAtEnd() {
        return current >= source.length();
    }

    private char advance() {
        return source.charAt(current++);
    }

    private void addToken(TokenType type) {
        addToken(type, null);
    }

    private void addToken(TokenType type, Object value) {
        String text = source.substring(start, current);
        tokens.add(new Token(type, text, value, line));
    }

    private boolean match(char expected) {
        if (isAtEnd()) return false;
        if (source.charAt(current) != expected) return false;

        current++;
        return true;
    }

    private char peek() {
        if (isAtEnd()) return '\0';
        return source.charAt(current);
    }

    private char peekNext() {
        if (current + 1 >= source.length()) return '\0';
        return source.charAt(current + 1);
    }

    private char peekNextNext() {
        if (current + 2 >= source.length()) return '\0';
        return source.charAt(current + 2);
    }

    private boolean isAlpha(char c) {
        return (c >= 'a' && c <= 'z') ||
                (c >= 'A' && c <= 'Z') ||
                c == '_';
    }

    private boolean isAlphaNumeric(char c) {
        return isAlpha(c) || isDigit(c);
    }

    private boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }
}
