package com.terminalvelocitycabbage.tvscript;

import com.terminalvelocitycabbage.tvscript.execution.Interpreter;
import com.terminalvelocitycabbage.tvscript.execution.TVScriptInstance;
import com.terminalvelocitycabbage.tvscript.parsing.Token;
import com.terminalvelocitycabbage.tvscript.parsing.TokenType;
import com.terminalvelocitycabbage.tvscript.errors.CompileError;
import com.terminalvelocitycabbage.tvscript.errors.RuntimeError;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EventTest {

    private Interpreter run(String source) {
        Interpreter interpreter = new Interpreter();
        new TVScript(interpreter).runScript(source);
        return interpreter;
    }

    @Test
    void testBasicEvent() {
        Interpreter interpreter = run("""
            event PlayerDeathEvent:
                string victim
                string killer
            
            var victimName = ""
            
            on PlayerDeathEvent(string victim, string killer):
                victimName = victim
            
            dispatch PlayerDeathEvent(victim: "Alice", killer: "Bob")
            """);
            
        assertEquals("Alice", interpreter.getEnvironment().get("victimName"));
    }

    @Test
    void testEventPatternMatching() {
        Interpreter interpreter = run("""
            event PlayerDeathEvent:
                string victim
                string killer
                string reason
            
            var stabbedCount = 0
            
            on PlayerDeathEvent(string reason: reason == "STABBED"):
                stabbedCount = stabbedCount + 1
            
            dispatch PlayerDeathEvent(victim: "Alice", killer: "Bob", reason: "STABBED")
            dispatch PlayerDeathEvent(victim: "Charlie", killer: "Bob", reason: "SHOT")
            dispatch PlayerDeathEvent(victim: "Dave", killer: "Bob", reason: "STABBED")
            """);
            
        assertEquals(2L, interpreter.getEnvironment().get("stabbedCount"));
    }

    @Test
    void testInitializedEvent() {
        Interpreter interpreter = run("""
            var initialized = false
            
            on InitializedEvent:
                initialized = true
            """);
            
        assertEquals(true, interpreter.getEnvironment().get("initialized"));
    }

    @Test
    void testEventRuntimeError() {
        assertThrows(RuntimeError.class, () -> {
            run("""
                event ErrorEvent:
                    integer value
                
                on ErrorEvent(integer value):
                    var x = 10 / value
                
                dispatch ErrorEvent(value: 0)
                """);
        });
    }

    @Test
    void testInitializedEventRunsOncePerScript() {
        TVScript script = new TVScript();
        script.runScript("""
            class Counter:
                public integer count = 0
                constructor(): pass
            const counter = new Counter()
            on InitializedEvent:
                counter.count = counter.count + 1
            """);
        script.runScript("on InitializedEvent: pass");
        TVScriptInstance counter = (TVScriptInstance) script.getInterpreter().getEnvironment().get("counter");
        assertEquals(1L, counter.get(new Token(TokenType.IDENTIFIER, "count", null, 0)));
    }

    @Test
    void testInitializedEventOfFailedScriptIsDropped() {
        TVScript script = new TVScript();
        assertThrows(RuntimeError.class, () -> script.runScript("""
            on InitializedEvent: print 1 / 0
            print 1 / 0
            """));
        script.getReporter().reset();
        assertDoesNotThrow(() -> script.runScript("on InitializedEvent: pass"));
    }

    @Test
    void testInitializedEventCannotBeDispatched() {
        assertThrows(CompileError.class, () -> new TVScript().runScript("dispatch InitializedEvent()"));
    }
}
