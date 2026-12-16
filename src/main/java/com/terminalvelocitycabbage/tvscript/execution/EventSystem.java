package com.terminalvelocitycabbage.tvscript.execution;

import com.terminalvelocitycabbage.tvscript.ast.Statement;

import java.util.Map;

/**
 * Interface for the event system used by TVScript.
 */
public interface EventSystem {

    /** Runs an on block whenever an event is dispatched */
    void registerListener(EventDefinition event, Statement.OnStatement stmt, Interpreter interpreter, Environment closure);

    /** Dispatches an event with the values of its fields */
    void dispatch(EventDefinition event, Map<String, Object> fields);

    /** Dispatches an event from Java, by its name including the script that defines it, such as outergrowth.player.PlayerJoined */
    void dispatch(String eventName, Map<String, Object> fields);
}
