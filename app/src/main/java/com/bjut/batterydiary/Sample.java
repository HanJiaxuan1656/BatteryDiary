package com.bjut.batterydiary;

/** One device reading. Units follow Android: tenths of °C, mV, µA and µAh. */
final class Sample {
    static final int NA = Integer.MIN_VALUE;
    static final int UNKNOWN = -1, OFF = 0, UNLOCKED = 1, LOCKED = 2;
    final int screen;
    final long time;
    final int level, source, temperature, millivolts, microamps, microampHours;
    final boolean boundary;

    Sample(long time, int level, int source, int temperature, int millivolts,
           int microamps, int microampHours, boolean boundary) {
        this(time, level, source, temperature, millivolts, microamps, microampHours, boundary, UNKNOWN);
    }

    Sample(long time, int level, int source, int temperature, int millivolts,
           int microamps, int microampHours, boolean boundary, int screen) {
        this.screen = screen;
        this.time = time;
        this.level = level;
        this.source = source;
        this.temperature = temperature;
        this.millivolts = millivolts;
        this.microamps = microamps;
        this.microampHours = microampHours;
        this.boundary = boundary;
    }

    boolean plugged() { return source > 0; }

    double watts() {
        if (millivolts <= 0 || microamps == NA) return Double.NaN;
        return Math.abs((double) microamps) * millivolts / 1_000_000_000d;
    }

    double celsius() { return temperature == NA ? Double.NaN : temperature / 10.0; }
}
