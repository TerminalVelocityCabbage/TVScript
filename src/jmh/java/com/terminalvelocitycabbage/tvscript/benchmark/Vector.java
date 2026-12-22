package com.terminalvelocitycabbage.tvscript.benchmark;

/** Exposed to scripts, to measure how fast they use Java classes */
public class Vector {

    public final double x;
    public final double y;

    public Vector(double x, double y) {
        this.x = x;
        this.y = y;
    }

    public Vector plus(Vector other) {
        return new Vector(x + other.x, y + other.y);
    }
}
