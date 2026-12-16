package com.terminalvelocitycabbage.tvscript;

import com.terminalvelocitycabbage.tvscript.ast.Statement;
import com.terminalvelocitycabbage.tvscript.parsing.Scanner;
import com.terminalvelocitycabbage.tvscript.parsing.Token;
import com.terminalvelocitycabbage.tvscript.parsing.Parser;
import com.terminalvelocitycabbage.tvscript.analysis.TypeChecker;
import com.terminalvelocitycabbage.tvscript.execution.Interpreter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.terminalvelocitycabbage.tvscript.errors.DefaultDiagnosticReporter;
import com.terminalvelocitycabbage.tvscript.errors.DiagnosticReporter;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StatementTest {
    private final DiagnosticReporter reporter = new DefaultDiagnosticReporter();
    private final ByteArrayOutputStream outContent = new ByteArrayOutputStream();
    private final PrintStream originalOut = System.out;

    @BeforeEach
    void setUp() {
        System.setOut(new PrintStream(outContent));
    }

    @AfterEach
    void tearDown() {
        System.setOut(originalOut);
    }

    private void run(String source) {
        reporter.reset();

        Scanner scanner = new Scanner(source, reporter);
        List<Token> tokens = scanner.scanTokens();
        Parser parser = new Parser(tokens, reporter);
        List<Statement> statements = parser.parseStatements();
        if (reporter.hasError()) throw new RuntimeException("Parse error");

        TypeChecker typeChecker = new TypeChecker(reporter);
        typeChecker.check(statements);
        if (reporter.hasError()) throw new RuntimeException("Type check error");

        Interpreter interpreter = new Interpreter(reporter);
        interpreter.interpret(statements);
    }

    @Test
    void testPrintStatement() {
        run("print 1 + 2");
        assertEquals("3\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testVariableDeclaration() {
        run("""
            integer a = 10
            print a""");
        assertEquals("10\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testVarKeyword() {
        run("""
            var a = 10
            print a""");
        assertEquals("10\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testAssignment() {
        run("""
            integer a = 10
            a = 20
            print a""");
        assertEquals("20\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testBlockScope() {
        run("""
            integer a = 10
            if true:
                integer b = 20
                print a + b""");
        assertEquals("30\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testShadowing() {
        // Redefining in outer scope is an error
        assertThrows(RuntimeException.class, () -> run("""
            integer a = 10
            integer a = 20"""));
        
        // a local can have the name of a global, but not of another local it's inside of
        run("""
            integer a = 10
            if true:
                integer a = 20
                print a
            print a""");
        assertEquals("20\n10\n", outContent.toString().replace("\r\n", "\n"));
        assertThrows(RuntimeException.class, () -> run("""
            function f():
                integer a = 10
                if true:
                    integer a = 20"""));
    }

    @Test
    void testVariableUsedBeforeDeclaration() {
        // This should be a compile-time error
        assertThrows(RuntimeException.class, () -> run("""
            print a
            integer a = 10"""));
    }

    @Test
    void testConstVariable() {
        run("""
            const integer a = 10
            print a""");
        assertEquals("10\n", outContent.toString().replace("\r\n", "\n"));
        
        // Assigning to const should be a runtime error (or compile error)
        // For now, let's say it's caught at runtime if we don't have the static pass yet.
        assertThrows(RuntimeException.class, () -> run("""
            const integer a = 10
            a = 20"""));
    }

    @Test
    void testIfElse() {
        run("""
            if true: print "yes" else: print "no" """);
        assertEquals("yes\n", outContent.toString().replace("\r\n", "\n"));

        outContent.reset();
        run("""
            if false: print "yes" else: print "no" """);
        assertEquals("no\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testNestedBlocks() {
        run("""
            integer a = 1
            if true:
                integer b = 2
                if true:
                    integer c = 3
                    print a + b + c""");
        assertEquals("6\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testInconsistentIndentation() {
        // Mixed styles or wrong increments should fail
        assertThrows(RuntimeException.class, () -> run("""
            if true:
              print 1
               print 2""")); // 3 spaces when indent is 2
    }

    @Test
    void testVarIncompatibleAssignment() {
        // var a = 10 (a is integer)
        // a = "hello" (error: integer expected)
        assertThrows(RuntimeException.class, () -> run("""
            var a = 10
            a = "hello" """));
    }

    @Test
    void testExplicitTypeIncompatibleAssignment() {
        // integer a = 10
        // a = "hello" (error: integer expected)
        assertThrows(RuntimeException.class, () -> run("""
            integer a = 10
            a = "hello" """));
    }

    @Test
    void testVarNoneInferenceError() {
        // Cannot infer type
        assertThrows(RuntimeException.class, () -> run("""
            var a
            """));
        // Cannot infer type from none
        assertThrows(RuntimeException.class, () -> run("""
            var a = none
            """));
    }

    @Test
    void testIfConditionBooleanError() {
        // Condition must be boolean
        assertThrows(RuntimeException.class, () -> run("""
            if 10:
                print "not boolean" """));
    }

    @Test

    void testReassignmentInScope() {
        run("""
            integer a = 10
            if true:
                a = 20
                print a""");
        assertEquals("20\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testReassignmentInNestedScopeIncompatible() {
        assertThrows(RuntimeException.class, () -> run("""
            integer a = 10
            if true:
                a = "hello" """));
    }

    @Test
    void testDecimalIntegerCompatibility() {
        // Decimal can be assigned integer
        run("""
            decimal a = 10.5
            a = 20
            print a""");
        assertEquals("20.0\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testImportBlockMultiline() {
        assertEquals(2, importedItems("""
            import sample.library.core:
                ThingA
                ThingB as B

            print 1"""));
    }

    // What an import lists, without checking that it exists
    private int importedItems(String source) {
        List<Statement> statements = new Parser(new Scanner(source, reporter).scanTokens(), reporter).parseStatements();
        assertFalse(reporter.hasError());
        return ((Statement.ImportStatement) statements.getFirst()).items().size();
    }

    @Test
    void testImportBlockBracketSyntax() {
        assertEquals(2, importedItems("""
            import sample.library.core: [ThingA, ThingB as B]

            print 2"""));
    }

    @Test
    void testImportBlockBracketTrailingCommaDisallowed() {
        assertThrows(RuntimeException.class, () -> run("""
            import sample.library.core: [ThingA, ThingB as B,]
            print 3"""));
    }

    @Test
    void testGroupedExpressions() {
        run("""
            integer x = 2
            print (1 + 2) * 3
            print (x + 2) * ((x))
            print 10 - (x - (1 - x))""");
        assertEquals("9\n8\n7\n", outContent.toString().replace("\r\n", "\n"));
    }
}
