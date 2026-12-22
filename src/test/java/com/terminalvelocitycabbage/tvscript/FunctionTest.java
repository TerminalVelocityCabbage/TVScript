package com.terminalvelocitycabbage.tvscript;

import com.terminalvelocitycabbage.tvscript.errors.CompileError;
import com.terminalvelocitycabbage.tvscript.execution.Environment;
import com.terminalvelocitycabbage.tvscript.execution.Interpreter;
import com.terminalvelocitycabbage.tvscript.stdlib.NativeFunctions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;

import static org.junit.jupiter.api.Assertions.*;

public class FunctionTest {

    private Interpreter interpreter;
    private static Environment globalEnvironment;
    private final ByteArrayOutputStream outContent = new ByteArrayOutputStream();
    private final PrintStream originalOut = System.out;

    @BeforeAll
    public static void setupGlobalEnvironment() {
        globalEnvironment = new Environment.GlobalBuilder()
                .withNativeFunctions(NativeFunctions.getAll())
                .build();
    }

    @BeforeEach
    public void setUp() {
        interpreter = new Interpreter(globalEnvironment);
        System.setOut(new PrintStream(outContent));
    }

    private void run(String source) {
        Scripts.run(source, interpreter);
    }

    private void assertOutput(String expected) {
        assertEquals(expected.trim(), outContent.toString().replace("\r\n", "\n").trim());
    }

    @Test
    public void testBasicFunction() {
        run("""
            function sayHello():
                print "hello"
            
            sayHello()
            """);
        assertOutput("hello");
    }

    @Test
    public void testFunctionWithParameters() {
        run("""
            function greet(string name):
                print "hello {name}"
            
            greet(name: "Junie")
            """);
        assertOutput("hello Junie");
    }

    @Test
    public void testFunctionWithReturn() {
        run("""
            function add(integer a, integer b) -> integer:
                return a + b
            
            print add(a: 5, b: 10)
            """);
        assertOutput("15");
    }

    @Test
    public void testClosure() {
        run("""
            function makeCounter() -> () -> integer:
                integer count = 0
                function counter() -> integer:
                    count = count + 1
                    return count
                return counter
            
            var c = makeCounter()
            print c()
            print c()
            """);
        assertOutput("1\n2");
    }

    @Test
    public void testNamedArgumentsOnly() {
        // This test should fail if positional arguments are used
        // But for now let's just test that named works
        run("""
            function sub(integer a, integer b) -> integer:
                return a - b
            
            print sub(b: 5, a: 10)
            """);
        assertOutput("5");
    }

    @Test
    public void testRecursiveFunction() {
        run("""
            function fib(integer n) -> integer:
                if n <= 1: return n
                return fib(n: n - 1) + fib(n: n - 2)
            
            print fib(n: 7)
            """);
        assertOutput("13");
    }

    @Test
    public void testAnonymousFunction() {
        run("""
            var square = (integer n) -> integer: return n * n
            print square(n: 4)
            """);
        assertOutput("16");
    }

    @Test
    public void testNativeFunction() {
        run("""
            print native abs(n: -10)
            print native abs(n: 5.5)
            """);
        assertOutput("10.0\n5.5");
    }

    @Test
    public void testNativeFunctionWrongArgument() {
        CompileError error = assertThrows(CompileError.class, () -> {
            run("""
                print native abs(wrong: -10)
                """);
        });
        assertEquals("Expected native abs(decimal n) -> decimal, but found unexpected argument 'wrong'.", error.getMessage());

        error = assertThrows(CompileError.class, () -> {
            run("""
                print native clock(extra: 1)
                """);
        });
        assertEquals("Expected native clock() -> decimal, but found unexpected argument 'extra'.", error.getMessage());
    }

    @Test
    public void testNativeFunctionMissingArgument() {
        CompileError error = assertThrows(CompileError.class, () -> {
            run("""
                print native abs()
                """);
        });
        assertEquals("Expected native abs(decimal n) -> decimal, but missing argument 'n'.", error.getMessage());
    }

    @Test
    public void testNativeFunctionRequiresNativeKeyword() {
        CompileError error = assertThrows(CompileError.class, () -> {
            run("""
                print abs(n: -10)
                """);
        });
        assertEquals("Native functions must be called with 'native'.", error.getMessage());
    }

    @Test
    public void testNativeFunctionCanBeFirstClass() {
        run("""
            var absoluteValue = native abs
            print absoluteValue(n: -12)
            """);
        assertOutput("12.0");
    }

    @Test
    public void testNativeReferenceMustBeNativeFunction() {
        CompileError error = assertThrows(CompileError.class, () -> {
            run("""
                function doThing():
                    pass

                var f = native doThing
                """);
        });
        assertEquals("'doThing' is not a native function.", error.getMessage());
    }

    @Test
    public void testCallNonFunction() {
        CompileError error = assertThrows(CompileError.class, () -> {
            run("""
                var x = 10
                x()
                """);
        });
        assertEquals("Can only call functions and classes.", error.getMessage());
    }

    @Test
    public void testMissingArgument() {
        CompileError error = assertThrows(CompileError.class, () -> {
            run("""
                function greet(string name):
                    print name
                greet()
                """);
        });
        assertEquals("Missing argument 'name'.", error.getMessage());
    }

    @Test
    public void testWrongArgumentType() {
        CompileError error = assertThrows(CompileError.class, () -> {
            run("""
                function add(integer a, integer b):
                    print a + b
                add(a: 10, b: "wrong")
                """);
        });
        assertEquals("Expected integer but got string.", error.getMessage());
    }

    @Test
    public void testOptionalArguments() {
        run("""
            function greet(string name = "programmer"):
                print "greetings {name}!"
            
            greet()
            greet(name: "Junie")
            """);
        assertOutput("greetings programmer!\ngreetings Junie!");
    }

    @Test
    public void testUnexpectedArgument() {
        CompileError error = assertThrows(CompileError.class, () -> {
            run("""
                function sayHello():
                    print "hello"
                sayHello(extra: "unexpected")
                """);
        });
        assertEquals("Unexpected argument 'extra'.", error.getMessage());
    }

    @Test
    public void testDuplicateArgumentInCall() {
        CompileError error = assertThrows(CompileError.class, () -> {
            run("""
                function greet(string name):
                    print name
                greet(name: "Junie", name: "Duplicate")
                """);
        });
        assertEquals("Duplicate argument 'name'.", error.getMessage());
    }

    @Test
    public void testPositionalThenNamedArguments() {
        String spawn = "function spawn(string mob, integer count = 1, boolean baby = false): print \"{count} {mob} {baby}\"\n";
        run(spawn + "spawn(\"pig\", baby: true)\nprint native abs(-2.0)");
        assertOutput("1 pig true\n2.0");
        assertFails("must be named too", spawn + "spawn(mob: \"pig\", 3)");
        assertFails("Duplicate argument 'mob'.", spawn + "spawn(\"pig\", mob: \"cow\")");
        assertFails("number 4", spawn + "spawn(\"pig\", 1, true, 4)");
    }

    private void assertFails(String message, String source) {
        RuntimeException error = assertThrows(RuntimeException.class, () -> Scripts.run(source));
        assertTrue(error.getMessage().contains(message), error.getMessage());
    }

    @Test
    public void testFieldsOfTypesAndEventsByPosition() {
        run("""
            type point:
                integer x
                integer y
            event Moved:
                point target
                integer speed
            on Moved(point target, integer speed): print "{target.x} {target.y} {speed}"
            dispatch Moved(new point(1, y: 2), 3)
            """);
        assertOutput("1 2 3");
    }

    @Test
    public void testPositionalArguments() {
        run("""
            function add(integer a, integer b) -> integer:
                return a + b
            
            print add(10, 20)
            """);
        assertOutput("30");
    }

    @Test
    public void testDefaultValueTypeMismatch() {
        CompileError error = assertThrows(CompileError.class, () -> {
            run("""
                function add(integer a, integer b = "wrong"):
                    print a + b
                add(a: 10)
                """);
        });
        assertEquals("Expected integer but got string.", error.getMessage());
    }

    @Test
    public void testInlineFunctionAfterGrouping() {
        run("""
            var scale = (integer n, integer by) -> integer: return (n + 1) * by
            print (scale(n: 2, by: 3))
            """);
        assertOutput("9");
    }

    @Test
    public void testParameterShadowsOuterNames() {
        run("""
            integer size = 1
            function grow(integer size, integer print2 = 5) -> integer:
                size = size + print2
                return size
            function print2(): pass
            print grow(size: 10)
            print size
            """);
        assertOutput("15\n1");
    }

    @Test
    public void testLocalCannotShadowParameter() {
        assertThrows(RuntimeException.class, () -> run("""
            function grow(integer size):
                integer size = 2
            grow(size: 1)
            """));
    }

    @Test
    public void testInlineFunctionReturnType() {
        run("""
            var twice = (integer n) -> integer: return n * 2
            integer four = twice(2)
            print four
            function describe(integer n) -> string:
                var half = (integer m) -> decimal:
                    decimal d = m
                    return d / 2
                return "half of {n} is {half(n)}"
            print describe(5)
            function apply<T>((integer n) -> T f) -> none: print f(3)
            apply(f: (integer n) -> list[integer]: return new list[](n, n))
            apply(f: (integer n) -> integer: return n + 1)
            """);
        assertOutput("4\nhalf of 5 is 2.5\n[3, 3]\n4");
    }

    @Test
    public void testInlineFunctionReturnTypeMismatch() {
        assertThrows(CompileError.class, () -> run("var f = (integer n) -> string: return n * 2"));
    }

    @Test
    public void testInlineFunctionInTernary() {
        run("""
            integer n = 3
            var f = true ? (integer q) -> integer: return n : (integer q) -> integer: return 2
            print f(q: 1)
            var g = false ? (integer q) -> integer: return q : (integer q) -> integer: return 2
            print g(q: 1)
            """);
        assertOutput("3\n2");
    }
}
