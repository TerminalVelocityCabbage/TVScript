package com.terminalvelocitycabbage.tvscript;

import com.terminalvelocitycabbage.tvscript.errors.CompileError;
import org.junit.jupiter.api.Test;
import java.io.ByteArrayOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class InheritanceTraitTest {

    private String run(String source) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        PrintStream outStream = new PrintStream(out);
        PrintStream errStream = new PrintStream(err);
        System.setOut(outStream);
        System.setErr(errStream);
        
        try {
            TVScript.run(source);
        } catch (Exception e) {
            errStream.println("Caught exception: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            e.printStackTrace(errStream);
        } finally {
            System.setOut(new PrintStream(new FileOutputStream(FileDescriptor.out)));
            System.setErr(new PrintStream(new FileOutputStream(FileDescriptor.err)));
        }
        
        String combined = out.toString() + err.toString();
        return combined.trim().replace("\r\n", "\n");
    }

    @Test
    public void testBasicInheritance() {
        String source = """
            class Entity:
                string name
                constructor(string name):
                    this.name = name
                
                onSpawn():
                    print "spawned {this.name}"
              
            class Player < Entity:
                integer health = 10
                constructor(string name):
                    super(name: name)

            on InitializedEvent:
                Player p = new Player(name: "Junie")
                p.onSpawn()
                print p.health
            """;
        String output = run(source);
        assertEquals("spawned Junie\n10", output);
    }

    @Test
    public void testOverrideInheritance() {
        String source = """
            class Entity:
                string name
                constructor(string name):
                    this.name = name
                
                onSpawn():
                    print "spawned {this.name}"
              
            class Player < Entity:
                integer health = 10
                constructor(string name):
                    super(name: name)
                
                override onSpawn():
                    print "player spawned {this.name}"

            on InitializedEvent:
                Player p = new Player(name: "Junie")
                p.onSpawn()
                print p.health
            """;
        String output = run(source);
        assertEquals("player spawned Junie\n10", output);
    }

    @Test
    public void testTraits() {
        String source = """
            trait EmitsSound:
                playSound()

            trait CanDie:
                default checkForDeath(integer health):
                    if health <= 0:
                        print "dead"

            class Actor[EmitsSound, CanDie]:
                constructor():
                    pass
                
                override playSound():
                    print "beep"

            on InitializedEvent:
                Actor a = new Actor()
                a.playSound()
                a.checkForDeath(health: 0)
            """;
        String output = run(source);
        assertEquals("beep\ndead", output);
    }
    
    @Test
    public void testTraitInheritance() {
        String source = """
            trait A:
                a()
            
            trait B < [A]:
                b()
            
            class C[B]:
                constructor():
                    pass
                override a():
                    print "override a"
                override b():
                    print "override b"
            
            on InitializedEvent:
                C c = new C()
                c.a()
                c.b()
            """;
        String output = run(source);
        assertEquals("override a\noverride b", output);
    }

    @Test
    public void testTypeImplementsTrait() {
        String source = """
            trait PositionLike:
                default printSomething(): print "PositionLike"
                printSomethingElse()

            type vector2d < [PositionLike]:
                decimal x
                decimal y
                
                override printSomethingElse(): print "vector2d"

            on InitializedEvent:
                vector2d point = new vector2d(x: 3.0, y: 4.0)
                print point has PositionLike
                print point is PositionLike
                point.printSomething()
                point.printSomethingElse()
            """;
        String output = run(source);
        assertEquals("true\ntrue\nPositionLike\nvector2d", output);
    }

    @Test
    public void testTypeImplementsTraitWithSupertrait() {
        String source = """
            trait CoordinateLike:
                pass

            trait PositionLike < [CoordinateLike]:
                pass

            type vector2d < [PositionLike]:
                decimal x
                decimal y

            on InitializedEvent:
                vector2d point = new vector2d(x: 3.0, y: 4.0)
                print point has PositionLike
                print point has CoordinateLike
            """;
        String output = run(source);
        assertEquals("true\ntrue", output);
    }

    @Test
    public void testIsHasAs() {
        String source = """
            trait T:
                pass
            class A:
                constructor():
                    pass
            class B[T] < A:
                constructor():
                    pass
            
            on InitializedEvent:
                B b = new B()
                A a = b
                print a is B
                print a is A
                print a has T
                
                if a is B -> realB:
                    print "it is B"
                
                B castedB = a as B
                print "casted"
            """;
        String output = run(source);
        assertEquals("true\ntrue\ntrue\nit is B\ncasted", output);
    }

    @Test
    public void testConflictError() {
        String source = """
            trait A:
                default m(): print "A"
            trait B:
                default m(): print "B"
            class C[A, B]:
                constructor(): pass
            """;
        String output = run(source);
        assertTrue(output.contains("must override method 'm' because it is provided by multiple traits"));
    }

    @Test
    public void testMissingImplementationError() {
        String source = """
            trait A:
                m()
            class C[A]:
                constructor(): pass
            """;
        String output = run(source);
        assertTrue(output.contains("must implement method 'm' from trait A"));
    }

    @Test
    public void testTraitConstantFields() {
        String source = """
            trait HasConfig:
                const integer MAX_HP = 100
                const string NAME = "Base"
            
            class Actor[HasConfig]:
                constructor(): pass
                
                printConfig():
                    print HasConfig.MAX_HP
                    print HasConfig.NAME
            
            on InitializedEvent:
                Actor a = new Actor()
                a.printConfig()
                print HasConfig.MAX_HP
            """;
        String output = run(source);
        assertEquals("100\nBase\n100", output);
    }

    @Test
    public void testTraitFieldAccessViaThisFails() {
        String source = """
            trait HasConfig:
                const integer MAX_HP = 100
            
            class Actor[HasConfig]:
                constructor(): pass
                
                printConfig():
                    print this.MAX_HP
            
            on InitializedEvent:
                Actor a = new Actor()
                a.printConfig()
            """;
        String output = run(source);
        assertTrue(output.contains("Undefined property 'MAX_HP' on 'this'."));
    }

    @Test
    public void testPatternMatchFieldAccess() {
        String source = """
            class Entity:
                string name
                constructor(string name):
                    this.name = name
            
            class Player < Entity:
                integer health = 100
                constructor(string name):
                    super(name: name)
            
            on InitializedEvent:
                Entity e = new Player(name: "Junie")
                if e is Player -> p:
                    print p.name
                    print p.health
            """;
        String output = run(source);
        assertEquals("Junie\n100", output);
    }

    @Test
    public void testSuperThroughThreeLevels() {
        String source = """
            class A:
                string name
                constructor(string name): this.name = name
                speak(): print "a {this.name}"

            class B < A:
                constructor(string name): super(name: name)
                override speak():
                    super.speak()
                    print "b"

            class C < B:
                constructor(string name): super(name: name)
                override speak():
                    super.speak()
                    print "c"

            class D < C:
                constructor(string name): super(name: name)

            on InitializedEvent:
                D d = new D(name: "x")
                d.speak()
            """;
        assertEquals("a x\nb\nc", run(source));
    }

    @Test
    public void testSuperCallsTraitDefault() {
        assertEquals("t\na\nt\nu\nu2\nt\n4", run("""
            trait T:
                default hi(): print "t"
                default count() -> integer: return 3
            trait U < [T]:
                override hi():
                    super.hi()
                    print "u"
            class Base:
                constructor(): pass
            class A[T] < Base:
                constructor(): super()
                override hi():
                    super.hi()
                    print "a"
            class B[U]:
                constructor(): pass
                override hi():
                    super.hi()
                    print "u2"
            type V < [T]:
                integer n
                override hi(): super.hi()
                override count() -> integer:
                    integer inherited = super.count()
                    return inherited + this.n
            A a = new A()
            a.hi()
            B b = new B()
            b.hi()
            V v = new V(n: 1)
            v.hi()
            print v.count()
            """));
    }

    @Test
    public void testTraitDefaultOfClassWithSuperclass() {
        assertEquals("t", run("""
            trait T:
                default hi(): print "t"
            class Base:
                constructor(): pass
            class A[T] < Base:
                constructor(): super()
            A a = new A()
            a.hi()
            """));
    }

    @Test
    public void testSuperMethodProvidedBySeveralTraitsIsAmbiguous() {
        CompileError error = assertThrows(CompileError.class, () -> TVScript.run("""
            trait T:
                default hi(): print "t"
            trait U:
                default hi(): print "u"
            class A[T, U]:
                constructor(): pass
                override hi(): super.hi()
            """));
        assertEquals("Several traits provide 'hi'. Call the one you want with TraitName.super.hi().", error.getMessage());
    }

    @Test
    public void testSuperPicksConstructorByArguments() {
        assertEquals("one 1\ntwo 1 2\nnone", run("""
            class A:
                constructor(integer x): print "one {x}"
                constructor(integer x, integer y): print "two {x} {y}"
                constructor(): print "none"
            class One < A:
                constructor(): super(x: 1)
            class Two < A:
                constructor(): super(x: 1, y: 2)

            class None < A:
                constructor(): super()
            One a = new One()
            Two b = new Two()

            None d = new None()
            """));
        CompileError error = assertThrows(CompileError.class, () -> TVScript.run("""
            class A:
                constructor(integer x): pass
            class B < A:
                constructor(): super(x: 1, z: 2)
            B b = new B()
            """));
        assertEquals("Unexpected argument 'z'.", error.getMessage());
    }
}
