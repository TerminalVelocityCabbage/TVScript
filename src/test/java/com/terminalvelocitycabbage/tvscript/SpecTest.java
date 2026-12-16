package com.terminalvelocitycabbage.tvscript;

import com.terminalvelocitycabbage.tvscript.errors.CompileError;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Tests written from the README before the feature they cover. Multi-script ones are in {@link ModuleSystemTest} */
class SpecTest {

    private static final String PLAYER = """
        class Player:
            integer hp = 3
            constructor(): pass
            twice(integer n) -> integer: return n * 2
        Player player = new Player()
        """;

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
        out.reset();
        TVScript.run(source);
        assertEquals(expected, out.toString().replace("\r\n", "\n").strip());
    }

    // mentions is what the message has to name for the error to be useful
    private void assertCompileError(String mentions, String source) {
        CompileError error = assertThrows(CompileError.class, () -> TVScript.run(source));
        assertTrue(error.getMessage().contains(mentions), error.getMessage());
    }

    // ---- this

    @Test
    void testBareFieldIsAnError() {
        assertCompileError("this.hp", """
            class Player:
                integer hp = 3
                constructor(): pass
                show(): print hp
            """);
    }

    @Test
    void testBareFieldInStringIsAnError() {
        assertCompileError("this.hp", """
            class Player:
                integer hp = 3
                constructor(): pass
                show(): print "{hp} hp"
            """);
    }

    @Test
    void testBareMethodIsAnError() {
        assertCompileError("this.heal", """
            class Player:
                constructor(): pass
                heal(): pass
                rest(): heal()
            """);
    }

    // ---- compile errors

    @Test
    void testUnknownType() {
        assertCompileError("Nope", "function f(Nope n): pass");
        assertCompileError("Nope", "function f() -> Nope: pass");
    }

    @Test
    void testUnknownMembers() {
        assertCompileError("nope", PLAYER + "function f(): player.nope()");
        assertCompileError("nope", PLAYER + "function f(): print player.nope");
        assertCompileError("nope", PLAYER + "player.nope = 5");
    }

    @Test
    void testWrongFieldType() {
        assertCompileError("integer", PLAYER + "player.hp = \"lots\"");
    }

    @Test
    void testWrongArguments() {
        assertCompileError("integer", PLAYER + "function f(): player.twice(n: \"x\")");
        assertCompileError("n", PLAYER + "function f(): player.twice()");
        assertCompileError("m", PLAYER + "function f(): player.twice(n: 1, m: 1)");
        assertCompileError("integer", "function f(integer n): pass\nfunction g(): f(n: \"x\")");
    }

    @Test
    void testMissingReturn() {
        assertCompileError("return", """
            function f(integer x) -> integer:
                if x > 1: return 2
            """);
    }

    @Test
    void testMethodOfSubclassThroughSuperclassVariable() {
        assertCompileError("sup", """
            class Human:
                constructor(): pass
            class Dude < Human:
                constructor(): super()
                sup(): print "sup"
            Human billy = new Dude()
            billy.sup()
            """);
    }

    // ---- operators and statements

    @Test
    void testCompoundAssignment() {
        assertPrints("5\n4\n8\n4\n1\n2\n1", """
            integer x = 3
            x += 2
            print x
            x -= 1
            print x
            x *= 2
            print x
            x /= 2
            print x
            x %= 3
            print x
            x++
            print x
            x--
            print x
            """);
    }

    @Test
    void testCompoundAssignmentOfMembersAndElements() {
        assertPrints("6\n[6, 2]", PLAYER + """
            player.hp += 2
            player.hp++
            print player.hp
            list[integer] numbers = new list[](1, 2)
            numbers[0] += 5
            print numbers
            """);
    }

    @Test
    void testStatementsSpanLines() {
        assertPrints("3", "integer a = 1 +\n    2\nprint a");
        assertPrints("3", """
            function add(integer a, integer b) -> integer: return a + b
            print add(
                a: 1,
                b: 2
            )
            """);
    }

    @Test
    void testSizeIsAnInteger() {
        assertPrints("2\n2\n1", """
            list[integer] numbers = new list[](1, 2)
            integer size = numbers.size
            print size
            set[integer] unique = new set[](1, 2, 2)
            size = unique.size
            print size
            map[string|integer] ages = new map[|]("brad": 20)
            size = ages.size
            print size
            """);
    }

    @Test
    void testBitwiseOperators() {
        assertPrints("8\n14\n6\n48\n3\n-1", """
            print 12 bitand 10
            print 12 bitor 10
            print 12 bitxor 10
            print 12 shiftleft 2
            print 12 shiftright 2
            print -1 shiftright 2
            """);
    }

    @Test
    void testExclusiveRange() {
        assertPrints("0\n1\ndone", """
            for [integer i] in 0..<2: print i
            for [integer i] in 0..<0: print "never"
            print "done"
            """);
    }

    // ---- numbers, strings and none

    @Test
    void testIntegersAre64Bit() {
        assertPrints("3000000000\n2147483648\n9223372036854775807", """
            print 3000000000
            print 2147483647 + 1
            print 9223372036854775807
            """);
    }

    @Test
    void testStringEscapes() {
        assertPrints("a\nb\tc \"d\" \\ {e} 3", """
            integer e = 3
            print "a\\nb\\tc \\"d\\" \\\\ \\{e} {e}"
            """);
    }

    @Test
    void testPlusOnStringsIsAnError() {
        assertCompileError("{", "print \"a\" + \"b\"");
        assertCompileError("{", "print \"a\" + 1");
    }

    @Test
    void testOnlyOptionalsHoldNone() {
        assertPrints("none\nnone", "integer? a = none\nprint a\nlist[integer] b = none\nprint b");
        assertCompileError("integer?", "integer a = none");
        assertCompileError("string?", "string a = none");
    }

    @Test
    void testDefaultFieldValues() {
        assertPrints("0 0.0 false [] none none 0\n[0, 0]", """
            type point:
                integer x
            class Stats:
                integer hp
                decimal speed
                boolean flying
                string name
                Stats parent
                integer? best
                point at
                constructor(): pass
                show(): print "{this.hp} {this.speed} {this.flying} [{this.name}] {this.parent} {this.best} {this.at.x}"
            Stats stats = new Stats()
            stats.show()
            list[integer] numbers = new list[2]
            print numbers
            """);
    }

    @Test
    void testUnsetLocalIsAnError() {
        assertCompileError("a", """
            function f():
                integer a
                print a
            """);
    }

    // ---- equality

    @Test
    void testValueEquality() {
        assertPrints("true\ntrue\ntrue\nfalse\ntrue", """
            type point:
                integer x
            print 1 == 1.0
            print new point(x: 1) == new point(x: 1)
            print new list[](1, 2) == new list[](1, 2)
            print new list[](1, 2) == new list[](2, 1)
            map[point|integer] heights = new map[|]
            heights[new point(x: 1)] = 5
            print heights.containsKey(new point(x: 1))
            """);
    }

    @Test
    void testOverriddenEquality() {
        assertPrints("true\n1\nItem 3", """
            class Item:
                const integer id
                constructor(integer id): this.id = id
                override equals(object other) -> boolean:
                    if other is Item -> item: return this.id == item.id
                    return false
                override hashCode() -> integer: return this.id
                override toString() -> string: return "Item {this.id}"
            print new Item(id: 3) == new Item(id: 3)
            set[Item] items = new set[](new Item(id: 3), new Item(id: 3))
            print items.size
            print new Item(id: 3)
            """);
    }

    // ---- scope

    @Test
    void testDefinitionsInAnyOrder() {
        assertPrints("parent\n4", """
            Child child = new Child()
            class Child < Parent:
                constructor(): super()
            class Parent:
                constructor(): print "parent"
            const integer four = 4
            show()
            function show(): print four
            """);
    }

    @Test
    void testLocalCanShadowGlobal() {
        assertPrints("2\n1", """
            integer size = 1
            function f():
                integer size = 2
                print size
            f()
            print size
            """);
    }

    // ---- classes

    @Test
    void testDefaultConstructor() {
        assertPrints("4", """
            class Counter:
                integer count = 4
            class Child < Counter:
                show(): print this.count
            Child child = new Child()
            child.show()
            """);
    }

    @Test
    void testMissingSuperCallIsAnError() {
        assertCompileError("super", """
            class A:
                constructor(integer n): pass
            class B < A:
                constructor(): pass
            """);
    }

    @Test
    void testSuperIsCalledAutomatically() {
        assertPrints("a\nb", """
            class A:
                constructor(): print "a"
            class B < A:
                constructor(): print "b"
            B b = new B()
            """);
    }

    @Test
    void testConstructorsWithTheSameNamesAreAnError() {
        assertCompileError("constructor", """
            class A:
                constructor(integer x): pass
                constructor(string x): pass
            """);
    }

    @Test
    void testConstFieldIsSetOnceByConstructor() {
        String human = """
            class Human:
                const string name
                constructor(string name): this.name = name
            Human billy = new Human(name: "billy")
            Human sally = new Human(name: "sally")
            """;
        assertPrints("billy\nsally", human + "print billy.name\nprint sally.name");
        assertCompileError("name", human + "billy.name = \"bob\"");
        assertCompileError("name", """
            class Human:
                const string name
                constructor(): pass
            """);
    }

    @Test
    void testSharedMembers() {
        assertPrints("2\n100\ntrue", """
            class Player:
                shared const integer MAX = 100
                shared var count = 0
                constructor(): Player.count = Player.count + 1
                shared isValid(integer health) -> boolean: return health <= Player.MAX
            Player a = new Player()
            Player b = new Player()
            print Player.count
            print Player.MAX
            print Player.isValid(health: 5)
            """);
    }

    @Test
    void testSharedMemberMisuse() {
        assertCompileError("MAX", """
            class Player:
                shared const integer MAX = 100
                constructor(): pass
            Player.MAX = 5
            """);
        assertCompileError("'this'", """
            class Player:
                integer hp = 1
                constructor(): pass
                shared show(): print this.hp
            """);
    }

    @Test
    void testPrivateMethodIsPrivateToItsClass() {
        assertPrints("ok", """
            class Vault:
                constructor(): pass
                private check(): print "ok"
                open(): this.check()
            Vault vault = new Vault()
            vault.open()
            """);
        assertThrows(RuntimeException.class, () -> TVScript.run("""
            class Vault:
                constructor(): pass
                private check(): pass
            Vault vault = new Vault()
            vault.check()
            """));
    }

    @Test
    void testOverrideIsRequired() {
        assertCompileError("override", """
            class A:
                constructor(): pass
                hi(): pass
            class B < A:
                constructor(): super()
                hi(): pass
            """);
    }

    @Test
    void testOverrideOfNothingIsAnError() {
        assertCompileError("hii", """
            class A:
                constructor(): pass
                override hii(): pass
            """);
    }

    @Test
    void testKeywordsAsMemberNames() {
        assertPrints("set 1\nstone", """
            class World:
                string type = "stone"
                constructor(): pass
                set(integer n): print "set {n}"
                on(): print this.type
            World world = new World()
            world.set(n: 1)
            world.on()
            """);
    }

    @Test
    void testPrivateMethodNameIsTakenInSubclasses() {
        assertCompileError("'helper' is already a private method of A", """
            class A:
                private helper(): pass
            class B < A:
                helper(): pass
            """);
    }

    @Test
    void testMembersOfNewObjects() {
        assertPrints("3", """
            class Box:
                integer size
                constructor(integer size): this.size = size
                bigger() -> Box: return new Box(this.size + 1)
            print new Box(2).bigger().size
            """);
    }

    @Test
    void testOperatorsPreferExactNumberTypes() {
        assertPrints("decimal\ninteger", """
            type vec:
                integer x
                operator multiply(vec left, decimal right) -> string: return "decimal"
                operator multiply(vec left, integer right) -> string: return "integer"
            print new vec(1) * 2.0
            print new vec(1) * 2
            """);
    }

    @Test
    void testIntegersInDecimalCollections() {
        assertPrints("[1.0, 2.0]\ntrue\n5.0", """
            list[decimal] values = new list[](1)
            values.add(2)
            print values
            print values.contains(2)
            map[decimal | decimal] scores = new map[|](1: 5)
            print scores[1]
            """);
    }

    @Test
    void testElseIf() {
        assertPrints("small", """
            integer n = 4
            if n > 10:
                print "big"
            else if n > 3:
                print "small"
            else:
                print "tiny"
            """);
    }

    @Test
    void testTypeParametersCannotBeCheckedAtRuntime() {
        assertCompileError("'is' can't check for T", "function f<T>(object o) -> boolean: return o is T");
    }

    private static final String COLOR = """
        enum Color:
            RED
            GREEN
        """;

    private static final String PERSON = """
        class Person:
            string firstName = "Ann"
            string? middleName
            Person? friend
            constructor(): pass
            greet(): print "hi"
            age() -> integer: return 30
        """;

    @Test
    void testEnums() {
        assertPrints("RED\ntrue\nfalse\nnone\ntrue\n1", COLOR + """
            Color color = Color.RED
            print color
            print color == Color.RED
            print color == Color.GREEN
            Color unset
            print unset
            object any = Color.GREEN
            print any is Color
            map[Color | integer] counts = new map[|](Color.RED: 1)
            print counts[color]
            """);
        assertCompileError("Undefined Color 'BLUE'", COLOR + "print Color.BLUE");
        assertCompileError("Expected Color", COLOR + "Color color = 1");
        assertCompileError("Cannot assign to constant", COLOR + "Color.RED = Color.GREEN");
        assertCompileError("can't be created with 'new'", COLOR + "Color color = new Color()");
        assertCompileError("written in capitals", "enum Color:\n    red\n");
        assertCompileError("already defined in Color", "enum Color:\n    RED\n    RED\n");
    }

    @Test
    void testEnumFields() {
        String layout = """
            enum Layout(integer direction, decimal weight = 1):
                LEFT(-1)
                RIGHT(direction: 1, weight: 2)
            """;
        assertPrints("-1 1.0\n1 2.0", "print \"{Layout.LEFT.direction} {Layout.LEFT.weight}\"\nprint \"{Layout.RIGHT.direction} {Layout.RIGHT.weight}\"\n" + layout);
        assertCompileError("Missing argument 'direction'", "enum Layout(integer direction):\n    LEFT\n");
        assertCompileError("Cannot assign to constant", layout + "Layout.LEFT.direction = 3");
    }

    @Test
    void testMatchOnEveryEnumValueNeedsNoDefault() {
        assertPrints("stop\ngo", COLOR + """
            function describe(Color color) -> string:
                match color:
                    Color.RED: return "stop"
                    Color.GREEN: return "go"
            print describe(Color.RED)
            print match Color.GREEN:
                Color.RED: "stop"
                Color.GREEN: "go"
            """);
        assertCompileError("exhaustive", COLOR + "match Color.RED:\n    Color.RED: print 1\n");
    }

    @Test
    void testFunctionTypes() {
        assertPrints("[1, 4, 9]\n[2, 4, 6]\n10\n10\n7", """
            const squareFunction = function square(integer num) -> integer:
                return num * num
            function apply(list[integer] numbers, function funcArg(integer num) -> integer) -> list[integer]:
                list[integer] newNumbers = new list[]
                for [integer num1] in numbers:
                    newNumbers.add(funcArg(num: num1))
                return newNumbers
            list[integer] numbers = new list[](1, 2, 3)
            print apply(numbers: numbers, funcArg: squareFunction)
            print apply(numbers, (integer num) -> integer: return num * 2)
            function makeMultiplier(integer factor) -> (integer x) -> integer:
                return (integer x) -> integer: return x * factor
            const double = makeMultiplier(factor: 2)
            print double(x: 5)
            map[string | (integer num) -> integer] operations = new map[|](
                "square": squareFunction,
                "double": (integer num) -> integer: return num * 2
            )
            print operations["double"](num: 5)
            class Button:
                (integer x) -> integer onClick
                constructor((integer x) -> integer onClick): this.onClick = onClick
            print new Button((integer x) -> integer: return x + 1).onClick(6)
            """);
    }

    @Test
    void testFunctionTypesHaveToMatch() {
        assertCompileError("Expected (integer num) -> integer but got (integer x) -> integer", "(integer num) -> integer f = (integer x) -> integer: return x");
        assertCompileError("but got (integer num) -> string", "(integer num) -> integer f = (integer num) -> string: return \"{num}\"");
        assertCompileError("Expected integer but got string", "(integer num) -> integer f = (integer num) -> integer: return num\nf(\"a\")");
        assertCompileError("Unexpected argument 'x'", "(integer num) -> integer f = (integer num) -> integer: return num\nf(x: 1)");
        assertCompileError("Expected string but got integer", "function f(function g() -> integer):\n    string s = g()\n");
        assertPrints("4", "() -> none f = () -> integer: return 3\nf()\nobject g = (integer x) -> integer: return x\nprint (g as (integer x) -> integer)(4)");
    }

    @Test
    void testFunctionTypesAreNeverLeftOut() {
        assertCompileError("has to say what it returns", "var f = (integer x) -> x * 2");
        assertCompileError("has to say what it returns", "function apply(function f(integer x) -> integer): pass\napply((integer x) -> x)");
        assertCompileError("The type of a function has to say", "function f = (integer x) -> integer: return x");
        assertCompileError("The type of a function has to say", "function apply(function f): pass");
        assertCompileError("The type of a function has to say", "class A:\n    function f\n");
        assertCompileError("The type of a function has to say", "object o\nprint o is function");
        assertCompileError("doesn't return anything", "var f = function (integer x): return x");
        assertPrints("2.0", "var f = (integer x) -> decimal: return x\nprint f(2)");
    }

    @Test
    void testSharedStillNeedsVarConstOrAType() {
        assertCompileError("write shared var count", "class A:\n    shared count = 0\n");
        assertCompileError("write shared var count", "class A:\n    shared count\n");
        assertPrints("3", "class A:\n    shared var a = 1\n    shared const b = 2\n    shared integer c\nprint A.a + A.b + A.c");
    }

    @Test
    void testFunctionTypesWithGenerics() {
        assertPrints("[\"1\", \"2\"]".replace("\"", ""), """
            function transform<A, B>(list[A] values, (A value) -> B change) -> list[B]:
                list[B] results = new list[]
                for [A value] in values: results.add(change(value))
                return results
            list[string] names = transform(new list[](1, 2), (integer value) -> string: return "{value}")
            print names
            """);
    }

    @Test
    void testFunctionsAreOnlyEqualToThemselves() {
        assertPrints("true\nfalse", """
            function a(integer x) -> integer: return x
            function b(integer x) -> integer: return x * 2
            print a == a
            print a == b
            """);
    }

    @Test
    void testOptionalAccess() {
        assertPrints("none\nAnn\nno name\nhi\nnone\nnone\n30", PERSON + """
            Person? nobody = none
            Person? ann = new Person()
            string? name = nobody?.firstName
            print name
            print ann?.firstName
            print nobody?.firstName or "no name"
            nobody?.greet()
            ann?.greet()
            print ann?.friend?.friend.firstName
            print ann and ann.middleName
            print ann?.age() or 0
            """);
        assertCompileError("Expected string but got string?", PERSON + "Person? ann\nstring name = ann?.firstName");
        assertCompileError("doesn't need a '?'", "integer a = 1\nprint a?.toString()");
    }

    @Test
    void testOptionalConditions() {
        assertPrints("set 1\nnot set\nBob\nnobody\n4", PERSON + """
            string? name = "Bob"
            Person? nobody
            if name?: print "set 1"
            if nobody?:
                print "set 2"
            else:
                print "not set"
            if name ? known: print known
            if nobody ? person:
                print person.firstName
            else:
                print "nobody"
            integer? count = 3
            print count? ? count + 1 : 0
            """);
        assertCompileError("Put a '?' after the value", "integer? a = 1\nif a: pass");
    }

    @Test
    void testCheckedOptionalsCanBeUsed() {
        assertPrints("2\n3\n1\n0\n5", """
            function next(integer? n) -> integer:
                if n == none: return 0
                return n + 1
            integer? a = 1
            if a? and a > 0: print next(a)
            if a != none:
                integer b = a + 2
                print b
            integer? c = none
            if !c?: c = 1
            print c + 0
            print next(none)
            integer? d = 4
            while d?:
                if d > 4: break
                d = d + 1
            print d or 0
            """);
    }

    @Test
    void testOptionalsSetAgainHaveToBeChecked() {
        String maybe = "function maybe() -> integer?: return none\n";
        assertCompileError("needs numbers", maybe + "integer? a = 1\nif a?:\n    a = maybe()\n    print a + 1\n");
        assertCompileError("needs numbers", maybe + "integer? a = 1\nif a?:\n    for 0..2:\n        print a + 1\n        a = maybe()\n");
        assertCompileError("needs numbers", "function f(integer? a) -> () -> integer:\n    if a?: return () -> integer: return a + 1\n    return () -> integer: return 0\n");
    }

    @Test
    void testCommentsBeforeCode() {
        assertPrints("1\n2", """
            // a script

            enum Color: // an enum
                // the first
                RED

            function f(Color color):
                // a block

                match color:
                    // a case
                    Color.RED: // after it
                        // its code
                        print 2
            print 1
            f(Color.RED)
            """);
    }

    @Test
    void testIndentationOfAnyWidth() {
        assertPrints("3\n2", "if true:\n  if false:\n    print 1\n  print 3\nprint 2");
        assertPrints("3\n2", "if true:\n\tif false:\n\t\tprint 1\n\tprint 3\nprint 2");
        assertPrints("3\n2", "if true:\n   if false:\n        print 1\n   print 3\nprint 2");
        assertCompileError("isn't indented like any", "if true:\n    if true:\n        print 1\n      print 3\n");
    }

    @Test
    void testOptionalsCanBeCheckedAgain() {
        assertPrints("none\nx\nx", """
            string? a = "s"
            function f():
                string? b = a
                while b?:
                    while b?: b = none
                print b
            f()
            a = "x"
            print a or "none"
            if a?: print a?.toString() or "none"
            """);
    }

    @Test
    void testOrWithFalse() {
        assertPrints("false\ntrue", """
            function first<T>(T? value, T fallback) -> T: return value or fallback
            print first(false, true)
            print first(none, true)
            """);
        assertCompileError("It's unclear if 'or'", "boolean? a = false\nprint a or true");
    }
}
