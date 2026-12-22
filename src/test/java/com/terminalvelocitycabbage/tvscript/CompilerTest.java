package com.terminalvelocitycabbage.tvscript;

import com.terminalvelocitycabbage.tvevents.Event;
import com.terminalvelocitycabbage.tvevents.EventBus;
import com.terminalvelocitycabbage.tvscript.TVScript.Script;
import com.terminalvelocitycabbage.tvscript.compilation.CompiledScripts;
import com.terminalvelocitycabbage.tvscript.compilation.ScriptCompiler;
import com.terminalvelocitycabbage.tvscript.errors.CompileError;
import com.terminalvelocitycabbage.tvscript.errors.RuntimeError;
import com.terminalvelocitycabbage.tvscript.execution.Environment;
import com.terminalvelocitycabbage.tvscript.execution.Interpreter;
import com.terminalvelocitycabbage.tvscript.execution.NativeClass;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What only compiled scripts have, and exposing Java members by name. That they do the same as interpreted ones is checked by {@link Scripts} */
public class CompilerTest {

    public static class Point {
        public static final Point ORIGIN = new Point(0, 0);
        public int x;
        private float y;

        public Point(int x, float y) {
            this.x = x;
            this.y = y;
        }

        public float getY() { return y; }
        public void setY(float y) { this.y = y; }
        public Point plus(Point other) { return new Point(x + other.x, y + other.y); }
        public static int distance(Point a, Point b) { return Math.abs(a.x - b.x); }
        public byte small(byte value) { return value; }
        public void secret() {}
        @Override public String toString() { return x + "|" + y; }
    }

    public record Hit(int damage) implements Event {}

    private static final Environment GLOBALS = new Environment.GlobalBuilder()
            .withClass(NativeClass.expose(Hit.class).constructor("damage").property("damage").build())
            .withClass(NativeClass.expose(Point.class).constructor("x", "y").constant("ORIGIN").property("x").property("y")
                    .method("plus", "other").method("distance", "a", "b").method("small", "value").build())
            .build();
    private static final String POINT = "native class Point:\n    pass\n";

    private final PrintStream originalOut = System.out;
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    @BeforeEach
    void captureOutput() {
        System.setOut(new PrintStream(out));
    }

    @AfterEach
    void restoreOutput() {
        System.setOut(originalOut);
    }

    private void assertPrints(String expected, String source) {
        Scripts.run(source, new Interpreter(GLOBALS));
        assertEquals(expected, out.toString().replace("\r\n", "\n").strip());
    }

    private static CompiledScripts compile(String path, String source) {
        return new ScriptCompiler(GLOBALS).compile(List.of(new Script(path, "test", source)));
    }

    @Test
    void testStackTraceShowsScriptLines() {
        CompiledScripts compiled = compile("mods/test/scripts/math.tvs", """
            function divide(integer a, integer b) -> integer:
                // the generated Java has other lines than this
                integer result = a /
                    b
                return result

            print divide(1, 0)
            """);
        RuntimeError error = assertThrows(RuntimeError.class, () -> compiled.load(GLOBALS, new EventBus()));
        List<String> trace = List.of(error.getStackTrace()).stream().filter(frame -> "math.tvs".equals(frame.getFileName())).map(frame -> frame.getMethodName() + ":" + frame.getLineNumber()).toList();
        assertEquals(List.of("divide:3", "load:7"), trace);
    }

    @Test
    void testEachLoadHasItsOwnState() {
        CompiledScripts compiled = compile("counter.tvs", """
            integer count = 0
            count += 1
            print count
            """);
        compiled.load(GLOBALS, new EventBus());
        compiled.load(GLOBALS, new EventBus());
        assertEquals("1\n1\n", out.toString().replace("\r\n", "\n"));
    }

    @Test
    void testExposedMembersAreCalledDirectly() {
        String java = String.join("", compile("a.tvs", POINT + "print new Point(1, 2).plus(Point.ORIGIN).x").sources().values());
        assertTrue(java.contains(".plus("), java);
        assertFalse(java.contains("ScriptRuntime.nativeClass("), java);
    }

    @Test
    void testExposedMembers() {
        assertPrints("5\n2.5\n6|3.5\n5\n0|0.0", POINT + """
            Point p = new Point(1, 2)
            p.x += 4
            p.y = 2.5
            print p.x
            print p.y
            print p.plus(new Point(y: 1, x: 1))
            print Point.distance(p, Point.ORIGIN)
            print Point.ORIGIN
            """);
    }

    @Test
    void testOnlyExposedMembersCanBeUsed() {
        CompileError error = assertThrows(CompileError.class, () -> compile("a.tvs", POINT + "new Point(1, 2).secret()"));
        assertTrue(error.getMessage().contains("secret"), error.getMessage());
        assertThrows(CompileError.class, () -> compile("a.tvs", POINT + "print new Point(1, 2).getClass()"));
    }

    @Test
    void testIntegerThatDoesNotFitJavaTypeIsAnError() {
        RuntimeError error = assertThrows(RuntimeError.class, () -> Scripts.run(POINT + "print new Point(1, 2).small(500)", new Interpreter(GLOBALS)));
        assertEquals("500 doesn't fit, as this has to be from -128 to 127.", error.getMessage());
    }

    @Test
    void testExposingWhatDoesNotExistIsAnError() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> NativeClass.expose(Point.class).method("add", "other"));
        assertEquals("Point has no public method 'add' with 1 parameter(s).", error.getMessage());
        assertThrows(IllegalArgumentException.class, () -> NativeClass.expose(Point.class).property("z"));
        assertThrows(IllegalArgumentException.class, () -> NativeClass.expose(Point.class).constructor("x"));
        assertThrows(IllegalArgumentException.class, () -> NativeClass.expose(Point.class).constant("x"));
    }

    @Test
    void testThisBeforeSuperclassIsConstructedIsAnError() {
        CompileError error = assertThrows(CompileError.class, () -> compile("a.tvs", """
            class A:
                constructor(integer n): pass
            class B < A:
                integer n = 1
                constructor(): super(this.n)
            """));
        assertTrue(error.getMessage().contains("Cannot use 'this' before the constructor of the superclass is done"), error.getMessage());
    }

    @Test
    void testRangeVariableSlicesList() {
        assertPrints("[2, 3]", """
            list[integer] numbers = new list[](1, 2, 3)
            range last = 1..2
            print numbers[last]
            """);
    }

    @Test
    void testIntegerBecomesDecimalForGenericsAndBranches() {
        assertPrints("1.0\n1.0", """
            class Box<T>:
                T value
                constructor(T value): this.value = value
            print new Box<decimal>(1).value
            print true ? 1 : 2.5
            """);
    }

    @Test
    void testJavaAndScriptsShareEvents() {
        EventBus events = new EventBus();
        compile("a.tvs", """
            native class Hit:
                pass
            native event Hit:
                Hit hit
            on Hit(Hit hit: hit.damage > 1): print "hit {hit.damage}"
            dispatch Hit(new Hit(5))
            """).load(GLOBALS, events);
        events.publish(new Hit(1)).now().join();
        events.publish(new Hit(3)).now().join();
        assertEquals("hit 5\nhit 3\n", out.toString().replace("\r\n", "\n"));
    }

    // ---- what doesn't work yet

    @Test
    @Incomplete("extending native classes")
    void testExtendingNativeClass() {
        assertPrints("4", POINT + """
            class Named < Point:
                constructor(): super(x: 4, y: 1)
            print new Named().x
            """);
    }

    @Test
    @Incomplete("compiling a native class with a trait")
    void testNativeClassWithTrait() {
        assertPrints("hi", """
            trait Greets:
                default greet() -> string: return "hi"
            native class Point[Greets]:
                pass
            print new Point(1, 2).greet()
            """);
    }

    @Test
    @Incomplete("compiling stored functions with more than 6 parameters")
    void testStoredFunctionWithManyParameters() {
        assertPrints("28", """
            function sum(integer a, integer b, integer c, integer d, integer e, integer f, integer g) -> integer: return a + b + c + d + e + f + g
            var stored = sum
            print stored(1, 2, 3, 4, 5, 6, 7)
            """);
    }

    @Test
    @Incomplete("compiling stored methods that have parameters with defaults")
    void testStoredMethodWithDefaults() {
        assertPrints("3", """
            class A:
                constructor(): pass
                add(integer a, integer b = 2) -> integer: return a + b
            var stored = new A().add
            print stored(1)
            """);
    }

    @Test
    @Incomplete("compiling a method of super as a value")
    void testStoredSuperMethod() {
        assertPrints("A", """
            class A:
                constructor(): pass
                name() -> string: return "A"
            class B < A:
                constructor(): pass
                override name() -> string:
                    var parent = super.name
                    return parent()
            print new B().name()
            """);
    }
}
