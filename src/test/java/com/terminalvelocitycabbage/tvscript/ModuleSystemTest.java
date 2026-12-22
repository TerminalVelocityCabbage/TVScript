package com.terminalvelocitycabbage.tvscript;

import com.terminalvelocitycabbage.tvscript.TVScript.Script;
import com.terminalvelocitycabbage.tvscript.errors.CompileError;
import com.terminalvelocitycabbage.tvscript.errors.DefaultDiagnosticReporter;
import com.terminalvelocitycabbage.tvscript.errors.DiagnosticReporter;
import com.terminalvelocitycabbage.tvscript.execution.Interpreter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ModuleSystemTest {
    private final ByteArrayOutputStream outContent = new ByteArrayOutputStream();
    private final PrintStream originalOut = System.out;
    private final List<Script> scripts = new ArrayList<>();

    @BeforeEach
    void setUp() {
        System.setOut(new PrintStream(outContent));
    }

    @AfterEach
    void tearDown() {
        System.setOut(originalOut);
    }

    private void addScript(String path, String module, String source) {
        scripts.removeIf(script -> script.path().equals(path));
        scripts.add(new Script(path, module, source));
    }

    // Loads the main script last
    private void runAll(String mainScriptPath) {
        List<Script> ordered = new ArrayList<>(scripts);
        ordered.sort((a, b) -> Boolean.compare(a.path().equals(mainScriptPath), b.path().equals(mainScriptPath)));
        Scripts.run(ordered, new Interpreter());
    }

    private void run(String source) {
        run(source, "default", "default.tvs");
    }

    private void run(String source, String module, String path) {
        addScript(path, module, source);
        runAll(path);
    }

    private void assertDenied(String message, Executable executable) {
        CompileError error = assertThrows(CompileError.class, executable);
        assertTrue(error.getMessage().contains(message), error.getMessage());
    }

    @Test
    void testErrorsNameTheScriptTheyAreIn() {
        List<String> reported = new ArrayList<>();
        DiagnosticReporter reporter = new DefaultDiagnosticReporter() {
            private String script;

            @Override
            public void startScript(String path) {
                script = path;
            }

            @Override
            public void compileError(CompileError error) {
                super.compileError(error);
                reported.add(script + ":" + error.token.line());
            }
        };
        List<Script> broken = List.of(new Script("mod/a.tvs", "mod", "import mod.b.bad\nprint bad(1)\nprint nope"), new Script("mod/b.tvs", "mod", "\npublic function bad(Nope n) -> integer: return 1"));
        assertThrows(CompileError.class, () -> new TVScript(reporter).runScripts(broken));
        assertEquals(List.of("mod/b.tvs:2", "mod/a.tvs:3"), reported);
    }

    @Test
    void testPrivateFieldIsPrivateToItsClass() {
        String vault = """
            class Vault:
                private string secret = "password"
                private shared const integer LENGTH = 8
                same(Vault other) -> boolean: return this.secret == other.secret
            
            Vault vault = new Vault()
            """;
        run(vault + "print vault.same(new Vault())");
        assertEquals("true\n", outContent.toString().replace("\r\n", "\n"));
        String denied = "Cannot access private field 'secret' from outside class 'Vault'.";
        assertDenied(denied, () -> run(vault + "print vault.secret"));
        assertDenied(denied, () -> run(vault + "class Thief:\n    steal(Vault v): print v.secret"));
        assertDenied(denied, () -> run(vault + "class Thief:\n    swap(Vault v): v.secret = \"mine\""));
        assertDenied(denied, () -> run(vault + "class Child < Vault:\n    peek(): print this.secret"));
        assertDenied("Cannot access private field 'LENGTH'", () -> run(vault + "print Vault.LENGTH"));
    }

    @Test
    void testFieldsArePublicByDefault() {
        addScript("lib/vault.tvs", "m", """
            public class Vault:
                string data = "open"
                public constructor(): pass
            """);
        addScript("main.tvs", "m", """
            import lib.vault.Vault
            Vault v = new Vault()
            v.data = "{v.data}ed"
            print v.data
            """);
        runAll("main.tvs");
        assertEquals("opened\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testMethodsUseTheirOwnPrivateMembersWhenCalledFromAnotherScript() {
        addScript("lib/vault.tvs", "m", """
            public class Vault:
                private shared const integer SIZE = 8
                private integer size = Vault.SIZE
                protected string owner = "me"
                public constructor(): pass
                public describe(): this.report()
                report(): print "{this.owner} {this.size}"
            """);
        addScript("main.tvs", "m", """
            import lib.vault.Vault
            Vault v = new Vault()
            v.describe()
            """);
        runAll("main.tvs");
        assertEquals("me 8\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testInheritedFieldKeepsItsVisibility() {
        addScript("lib/vault.tvs", "m", """
            public class Vault:
                protected string owner = "me"
                public constructor(): pass
            """);
        addScript("main.tvs", "m", """
            import lib.vault.Vault
            class Safe < Vault:
                constructor(): super()
            Safe s = new Safe()
            print s.owner
            """);
        assertDenied("Cannot access protected field 'owner' from here.", () -> runAll("main.tvs"));
    }

    @Test
    void testPublicVisibility() {
        run("""
            class Vault:
                public string data = "open"
                constructor(): pass
            
            Vault v = new Vault()
            print v.data
            """);
        assertEquals("open\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testPrivateVisibilityInSameClass() {
        run("""
            class Vault:
                private string secret = "password"
                constructor(): pass
                
                public reveal():
                    print this.secret
            
            Vault v = new Vault()
            v.reveal()
            """);
        assertEquals("password\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testModuleVisibility() {
        // This test will need to be refined once we have actual multi-script support in tests
        // For now, it demonstrates the desired behavior in a single "script" 
        // which by definition is in the same module and package.
        run("""
            class Internal:
                module string internalData = "module-only"
                constructor(): pass
            
            Internal i = new Internal()
            print i.internalData
            """);
        assertEquals("module-only\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testCrossScriptProtectedVisibility() {
        // Scripts in the same folder should be able to access protected members
        addScript("src/main.tvs", "m1", """
            import src.friend.PackageFriend
            
            PackageFriend f = new PackageFriend()
            print f.greeting
            """);
        addScript("src/friend.tvs", "m1", """
            protected class PackageFriend:
                protected string greeting = "hello"
                constructor(): pass
            """);
        
        runAll("src/main.tvs");
        assertEquals("hello\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testCrossFolderProtectedVisibilityFails() {
        // Scripts in different folders should NOT be able to access protected members
        addScript("src/main.tvs", "m1", """
            import src.other.friend.PackageFriend
            
            PackageFriend f = new PackageFriend()
            print f.greeting
            """);
        addScript("src/other/friend.tvs", "m1", """
            public class PackageFriend:
                protected string greeting = "hello"
                constructor(): pass
            """);
        
        assertDenied("Cannot access protected field 'greeting' from here.", () -> runAll("src/main.tvs"));
    }

    @Test
    void testCrossScriptModuleVisibility() {
        // Scripts in the same module should be able to access module members
        addScript("modules/engine/scripts/a.tvs", "engine", """
            public class Internal:
                module string data = "internal"
                public constructor(): pass
            """);
        addScript("modules/engine/scripts/b.tvs", "engine", """
            import engine.a.Internal
            Internal i = new Internal()
            print i.data
            """);
        
        runAll("modules/engine/scripts/b.tvs");
        assertEquals("internal\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testCrossModuleVisibilityFails() {
        // Scripts in different modules should NOT be able to access module members
        addScript("modules/moduleA/scripts/a.tvs", "moduleA", """
            public class Internal:
                module string data = "internal"
                public constructor(): pass
            """);
        addScript("modules/moduleB/scripts/b.tvs", "moduleB", """
            import moduleA.a.Internal
            Internal i = new Internal()
            print i.data
            """);
        
        assertDenied("Cannot access module field 'data' from here.", () -> runAll("modules/moduleB/scripts/b.tvs"));
    }

    @Test
    void testInheritanceProtectedAccess() {
        // Subclass in same package should access protected super member
        addScript("src/Parent.tvs", "m", """
            protected class Parent:
                protected string value = "protected"
                constructor(): pass
            """);
        addScript("src/Child.tvs", "m", """
            import src.Parent.Parent
            class Child < Parent:
                public constructor(): pass
                public show():
                    print this.value
            
            Child c = new Child()
            c.show()
            """);
        
        runAll("src/Child.tvs");
        assertEquals("protected\n", outContent.toString().replace("\r\n", "\n"));
    }
    @Test
    void testMultipleVisibilityModifiersError() {
        addScript("error.tvs", "default", """
            public private class Broken:
                pass
            """);
        assertDenied("Only one visibility modifier is allowed", () -> runAll("error.tvs"));
    }

    @Test
    void testDefinitionsArePrivateByDefault() {
        addScript("a.tvs", "m1", """
            class Secret:
                string data = "shh"
            """);
        addScript("b.tvs", "m1", """
            import a.Secret
            Secret s = new Secret()
            print s.data
            """);
        assertDenied("Cannot access private 'Secret' from here. Put 'public' before its definition", () -> runAll("b.tvs"));
    }

    @Test
    void testImportAliasing() {
        addScript("lib.tvs", "lib", """
public class Util:
    public shared const string version = "1.0"
    public constructor(): pass
""");
        addScript("main.tvs", "app", """
import lib.Util as MyUtil
print MyUtil.version
""");
        runAll("main.tvs");
        assertEquals("1.0\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testQualifiedAccess() {
        addScript("net.tvs", "net", """
public class Client:
    public string id = "net-client"
    public constructor(): pass
""");
        addScript("main.tvs", "app", """
import net as network
network.Client c = new network.Client()
print c.id
""");
        runAll("main.tvs");
        assertEquals("net-client\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testInlineImportBlock() {
        addScript("math.tvs", "math", """
public integer add(integer a, integer b):
    return a + b

public integer sub(integer a, integer b):
    return a - b
""");
        addScript("main.tvs", "app", """
import math : [add, sub as subtract]
print add(1, 2)
print subtract(10, 4)
""");
        runAll("main.tvs");
        assertEquals("3\n6\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testImportBlock() {
        addScript("math.tvs", "math", """
public integer add(integer a, integer b):
    return a + b

public integer sub(integer a, integer b):
    return a - b
""");
        addScript("main.tvs", "app", """
import math: 
    add
    sub as subtract
print add(1, 2)
print subtract(10, 4)
""");
        runAll("main.tvs");
        assertEquals("3\n6\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testTopLevelVisibility() {
        addScript("lib.tvs", "lib", """
private integer hidden = 1
public integer shown = 2
""");
        addScript("main.tvs", "app", """
import lib.shown
import lib.hidden
print shown
""");
        assertDenied("Cannot access private 'hidden' from here.", () -> runAll("main.tvs"));
    }

    @Test
    void testQualifiedAccessWithoutImport() {
        addScript("math.tvs", "math", """
public integer add(integer a, integer b):
    return a + b
""");
        addScript("main.tvs", "app", """
print math.add(5, 5)
""");
        runAll("main.tvs");
        assertEquals("10\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testScriptsCanReuseNames() {
        addScript("lib/a.tvs", "m", """
            integer count = 1
            class Config:
                constructor(): print "lib config"
            function helper(): print "lib helper {count}"
            public function go():
                helper()
                Config c = new Config()
            """);
        addScript("main.tvs", "m", """
            import lib.a.go
            integer count = 2
            class Config:
                constructor(): print "main config"
            function helper(): print "main helper {count}"
            helper()
            Config c = new Config()
            go()
            """);
        runAll("main.tvs");
        assertEquals("main helper 2\nmain config\nlib helper 1\nlib config\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testSameClassInTwoMods() {
        for (String mod : List.of("outergrowth", "othermod")) {
            addScript("modules/" + mod + "/scripts/trees/conifers.tvs", mod, """
                public class Conifer:
                    constructor(): print "%s"
                """.formatted(mod));
        }
        addScript("modules/outergrowth/scripts/main.tvs", "outergrowth", """
            import outergrowth.trees.conifers.Conifer
            import othermod.trees.conifers.Conifer as OtherConifer
            Conifer a = new Conifer()
            OtherConifer b = new OtherConifer()
            """);
        runAll("modules/outergrowth/scripts/main.tvs");
        assertEquals("outergrowth\nothermod\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testImportOfMissingNameIsAnError() {
        addScript("lib.tvs", "m", "public integer shown = 1");
        addScript("main.tvs", "m", """
            import lib.nope
            print 1
            """);
        assertDenied("Nothing named 'lib.nope' to import.", () -> runAll("main.tvs"));
    }

    @Test
    void testMethodsArePublicByDefault() {
        addScript("lib/player.tvs", "m", """
            public class Player:
                constructor(): pass
                heal(): print "healed"
            """);
        addScript("main.tvs", "m", """
            import lib.player.Player
            Player p = new Player()
            p.heal()
            """);
        runAll("main.tvs");
        assertEquals("healed\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testProtectedIncludesSubclasses() {
        addScript("lib/entity.tvs", "m", """
            public class Entity:
                protected string name = "joe"
                constructor(): pass
            """);
        addScript("main.tvs", "m", """
            import lib.entity.Entity
            class Player < Entity:
                constructor(): super()
                show(): print this.name
            Player p = new Player()
            p.show()
            """);
        runAll("main.tvs");
        assertEquals("joe\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testScriptsCanUseEachOther() {
        addScript("a.tvs", "m", """
            import b : [LIMIT, Child]
            public function doubled() -> integer: return LIMIT * 2
            public class Base:
                name() -> string: return "base"
            print new Child().name()
            """);
        addScript("b.tvs", "m", """
            import a : [doubled, Base]
            public const integer LIMIT = 4
            public class Child < Base:
                override name() -> string: return "child of {super.name()}"
            print doubled()
            """);
        runAll("b.tvs");
        assertEquals("child of base\n8\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testImportedVariablesAreShared() {
        addScript("lib.tvs", "m", """
            public integer count = 1
            public function show(): print count
            """);
        addScript("main.tvs", "m", """
            import lib.count
            import lib.show
            count += 1
            lib.count += 1
            show()
            print count
            """);
        runAll("main.tvs");
        assertEquals("3\n3\n", outContent.toString().replace("\r\n", "\n"));
    }

    @Test
    void testImportClash() {
        addScript("lib.tvs", "m", "public integer count = 1");
        addScript("main.tvs", "m", """
            import lib.count
            integer count = 2
            """);
        assertDenied("'count' already exists in this script. Use 'as' to import it by another name.", () -> runAll("main.tvs"));
    }

    @Test
    void testSameEventInTwoMods() {
        for (String mod : List.of("a", "b")) {
            addScript("modules/" + mod + "/scripts/events.tvs", mod, """
                public event Joined:
                    string name = "nobody"
                on Joined(string name): print "%s {name}"
                """.formatted(mod));
        }
        addScript("main.tvs", "m", """
            import b.events.Joined
            dispatch Joined(name: "joe")
            dispatch a.events.Joined()
            """);
        runAll("main.tvs");
        assertEquals("b joe\na nobody\n", outContent.toString().replace("\r\n", "\n"));
    }
}
