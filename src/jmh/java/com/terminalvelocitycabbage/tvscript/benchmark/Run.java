package com.terminalvelocitycabbage.tvscript.benchmark;

import com.terminalvelocitycabbage.tvevents.Event;

/** Asks a script to do its work once, which is the same way in for interpreted and compiled ones */
public class Run implements Event {

    public final long size;
    public double result;

    public Run(long size) {
        this.size = size;
    }
}
