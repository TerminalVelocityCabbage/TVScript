package com.terminalvelocitycabbage.tvscript.execution.values;

public record RangeValue(long start, long end) implements ScriptValue {

    @Override
    public String toString() {
        return start + ".." + end;
    }
}
