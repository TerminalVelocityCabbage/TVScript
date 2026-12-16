package com.terminalvelocitycabbage.tvscript.execution;

import com.terminalvelocitycabbage.tvscript.ast.Statement.EventStatement;

/**
 * An event and its name including the script that defines it, as two mods can have an event with the same name.
 */
public record EventDefinition(String fullName, EventStatement statement, Environment scope) {}
