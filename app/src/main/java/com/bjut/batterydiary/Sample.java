package com.bjut.batterydiary;

/** Raw framework integers. Current and charge units are checked separately at read time. */
final class Sample {
    static final int NA = Integer.MIN_VALUE;
    static final int UNKNOWN = -1, OFF = 0, UNLOCKED = 1, LOCKED = 2;
    final int screen;
    final long time;
    final int level, source, temperature, millivolts, microamps, microampHours;
    final boolean boundary;
    final SensorUnits units;

    Sample(long time, int level, int source, int temperature, int millivolts,
           int microamps, int microampHours, boolean boundary) {
        this(time, level, source, temperature, millivolts, microamps, microampHours, boundary, UNKNOWN);
    }

    Sample(long time, int level, int source, int temperature, int millivolts,
           int microamps, int microampHours, boolean boundary, int screen) {
        this(time, level, source, temperature, millivolts, microamps, microampHours, boundary, screen, SensorUnits.NONE);
    }

    private Sample(long time, int level, int source, int temperature, int millivolts,
                   int microamps, int microampHours, boolean boundary, int screen, SensorUnits units) {
        this.units = units;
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

    Sample asBoundary() {
        return boundary ? this : new Sample(time, level, source, temperature, millivolts,
                microamps, microampHours, true, screen, units);
    }

    Sample withUnits(SensorUnits evidence) {
        return units == evidence ? this : new Sample(time, level, source, temperature, millivolts,
                microamps, microampHours, boundary, screen, evidence);
    }

    double currentMa() { return units.current(this).convert(microamps); }
    double chargeMah() { return units.charge(this).convert(microampHours); }
    double watts() {
        return millivolts > 0 ? Math.abs(currentMa()) * millivolts / 1_000_000d : Double.NaN;
    }

    double celsius() { return temperature == NA ? Double.NaN : temperature / 10.0; }
}
