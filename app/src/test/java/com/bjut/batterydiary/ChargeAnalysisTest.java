package com.bjut.batterydiary;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

import static com.bjut.batterydiary.Analysis.*;
import static com.bjut.batterydiary.ChargeAnalysis.*;
import static org.junit.Assert.*;

public class ChargeAnalysisTest {
    private Sample point(int minute, int level, int source, int screen, boolean boundary) {
        return new Sample(DAY + minute*MINUTE, level, source, Sample.NA, Sample.NA, Sample.NA,
                Sample.NA, boundary, screen);
    }
    private Sample on(int minute, int level) { return point(minute, level, 0, Sample.UNLOCKED, false); }
    private Sample ac(int minute, int level) { return point(minute, level, 1, Sample.OFF, false); }
    private Sample usb(int minute, int level) { return point(minute, level, 2, Sample.OFF, false); }

    @Test public void cycleCrossesMidnightWithoutSubtractingTopUpsOrAddingMissingDrain() {
        List<Sample> rows = Arrays.asList(ac(-15,100), on(-14,100), on(-4,97), ac(0,96), ac(5,99),
                point(6,99,0,Sample.OFF,false), on(16,98), on(36,90), on(41,89),
                point(42,85,0,Sample.LOCKED,true), on(46,85));
        Cycle cycle = latestCycle(rows);
        assertTrue(cycle.fromFull);
        assertSame(rows.get(1), cycle.start);
        assertSame(rows.get(rows.size()-1), cycle.end);
        assertEquals(33*MINUTE, cycle.onBattery);
        assertEquals(19*MINUTE, cycle.unlocked);
        assertEquals(6*MINUTE, cycle.plugged);
        assertEquals(21*MINUTE, cycle.missing);
        assertEquals(6, cycle.drop);
        assertEquals(cycle.end.time - cycle.start.time, cycle.onBattery + cycle.plugged + cycle.missing);
    }
    @Test public void partialChargeMustActuallyGainBeforeUnplugAndNeverOverridesObservedFull() {
        List<Sample> rows = Arrays.asList(ac(0,72),ac(5,80),on(6,80),on(12,77),usb(13,77),on(14,77));
        Cycle partial = latestCycle(rows);
        assertFalse(partial.fromFull);
        assertSame(rows.get(2),partial.start);
        assertEquals(3,partial.drop);
        assertNull(latestCycle(rows.subList(2,6)));
        assertNull(latestCycle(Arrays.asList(ac(1,60),ac(18,80),on(19,80))));
        assertNull(latestCycle(Arrays.asList(ac(1,60),ac(7,80),on(26,80))));
        assertNull(latestCycle(Arrays.asList(ac(1,60),ac(7,80),on(8,80),ac(15,100))));
    }

    @Test public void requiresObservedFullAndAdjacentUnplugAndUsesOnlyNewestCycle() {
        assertNull(latestCycle(Collections.emptyList()));
        assertNull(latestCycle(Arrays.asList(ac(0,99), on(1,99))));
        assertNull(latestCycle(Arrays.asList(on(0,100), on(1,99))));
        assertNull(latestCycle(Arrays.asList(ac(0,100), on(16,90))));
        assertNull(latestCycle(Arrays.asList(ac(0,100), point(2,100,0,Sample.OFF,true))));
        assertNull(latestCycle(Arrays.asList(ac(0,100), on(1,100), ac(9,100))));
        assertNull(latestCycle(Arrays.asList(ac(0,100), on(2,100), on(1,99))));
        Cycle c = latestCycle(Arrays.asList(ac(0,100), on(1,100), on(2,90), ac(3,90), ac(8,100),
                point(9,100,0,Sample.UNKNOWN,false), on(11,99)));
        assertEquals(2*MINUTE,c.onBattery);
        assertEquals(2*MINUTE,c.unknownScreen);
        assertEquals(1,c.drop);
    }

    @Test public void fullChargeCanSettleBeforeUnplugButNotAcrossAMissingInterval() {
        List<Sample> rows = Arrays.asList(ac(0,100),ac(4,99),on(5,99),on(12,96));
        Cycle cycle = latestCycle(rows);
        assertTrue(cycle.fromFull);
        assertSame(rows.get(2),cycle.start);
        assertEquals(7*MINUTE,cycle.onBattery);
        assertEquals(3,cycle.drop);
        assertNull(latestCycle(Arrays.asList(ac(0,100),ac(16,99),on(17,99))));
        assertNull(latestCycle(Arrays.asList(ac(0,100),point(2,99,1,Sample.OFF,true),on(3,99))));
        assertNull(latestCycle(Arrays.asList(ac(0,100),on(1,100),ac(8,100),ac(10,99))));
    }

    @Test public void newerProtectedChargeSurvivesAnOlderUnobservedUnplugOrClockReset() {
        for (int previous : new int[]{0, 60}) {
            Cycle cycle = latestCycle(Arrays.asList(ac(previous,100),on(20,65),ac(21,65),ac(31,80),on(32,80),on(40,77)));
            assertFalse(cycle.fromFull);
            assertEquals(8*MINUTE,cycle.onBattery);
            assertEquals(0,cycle.missing);
            assertEquals(3,cycle.drop);
        }
    }

    @Test public void speedUsesRealElapsedTimeAndRetainsPlateausAndNetLoss() {
        List<Sample> rows = Arrays.asList(ac(0,10),ac(1,12),ac(3,16),ac(5,19),ac(8,16),ac(10,17));
        double[] values = speeds(rows);
        assertTrue(Double.isNaN(values[0]));
        assertTrue(Double.isNaN(values[1]));
        assertEquals(2, values[2], .0001);
        assertEquals(1.8, values[3], .0001);
        assertEquals(0, values[4], .0001);
        assertEquals(-.4, values[5], .0001);
        assertEquals(.7, average(new Session(rows,false)), .0001);
        assertTrue(Double.isNaN(average(new Session(rows.subList(0,2),false))));
    }

    @Test public void speedResetsAcrossReplugSourceChangesLongGapsAndRestarts() {
        List<Sample> rows = Arrays.asList(ac(0,20),usb(3,26),usb(5,29),on(6,30),usb(8,32),usb(11,35),
                point(12,35,2,Sample.OFF,true),usb(13,36),usb(31,52),usb(35,55));
        double[] values = speeds(rows);
        for (int i=0; i<values.length; i++) {
            if (i==5) assertEquals(1,values[i],.0001);
            else if (i==9) assertEquals(.75,values[i],.0001);
            else assertTrue(Double.isNaN(values[i]));
        }
    }

    private long timeToFull(Session s, Sample live) { return forecast(s, live).remaining; }
    @Test public void estimateRequiresRealRecentGainsAndAnActiveFreshSession() {
        Session s = new Session(Arrays.asList(ac(0,30),ac(2,33),ac(5,35)),true);
        Forecast basis = forecast(s, s.last);
        assertFalse(basis.system());
        assertEquals(5*MINUTE, basis.observed);
        assertEquals(5, basis.gain);
        assertEquals(65*MINUTE,timeToFull(s,ac(5,35)));
        assertEquals(-1,timeToFull(new Session(s.samples,false),ac(5,35)));
        assertEquals(-1,timeToFull(s,ac(8,35)));
        assertEquals(-1,timeToFull(s,ac(4,35)));
        assertEquals(-1,timeToFull(s,usb(5,35)));
        assertEquals(-1,timeToFull(s,on(5,35)));
        assertEquals(-1,timeToFull(s,ac(5,36)));
        for (List<Sample> points : Arrays.asList(
                Arrays.asList(ac(0,30),ac(1,31),ac(4,34)),
                Arrays.asList(ac(0,30),ac(1,31),ac(5,31)),
                Arrays.asList(ac(0,30),ac(5,34),ac(10,34)),
                Arrays.asList(ac(0,30),ac(5,34),ac(6,33)),
                Arrays.asList(ac(0,30),ac(5,34),usb(6,36)),
                Arrays.asList(ac(0,30),ac(5,34),ac(22,40)),
                Arrays.asList(ac(0,95),ac(4,99),ac(5,100)))) {
            Session invalid = new Session(points,true);
            assertEquals(-1,timeToFull(invalid,invalid.last));
        }
    }
    @Test public void estimateIgnoresOldSlowChargingAndSwitchesToNewSourceWindow() {
        List<Sample> rows = Arrays.asList(usb(0,10),usb(10,11),ac(11,11),ac(16,16),ac(26,26),ac(27,27));
        Session session = new Session(rows,true);
        assertEquals(73*MINUTE,timeToFull(session,session.last));
    }
    @Test public void estimateUsesTheLiveClockToExpireOldReadings() {
        Session session = new Session(Arrays.asList(ac(0,30),ac(12,40),ac(15,45)),true);
        assertEquals(55*MINUTE,timeToFull(session,session.last));
        assertEquals(-1,timeToFull(session,ac(16,45)));
    }

    @Test public void onlyGroupBriefUnchangedPointsBetweenObservedPowerTransitions() {
        List<Sample> rows = new java.util.ArrayList<>();
        int[] sources = {0,2,0,1,2,1};
        long[] times = {0,5000,5014,5943,6825,6827};
        for (int i=0;i<times.length;i++) rows.add(new Sample(DAY+times[i],22,sources[i],300,4000,0,0,false));
        List<Session> history = sessions(rows,false,DAY+10000);
        assertEquals(4,history.size());
        assertEquals(2,briefSwitches(history,1));
        assertEquals(0,briefSwitches(history,0));
        assertEquals(3,history.get(0).samples.size());
        rows.set(1,new Sample(DAY+5000,22,2,300,4000,0,0,true));
        assertEquals(0,briefSwitches(sessions(rows,false,DAY+10000),1));
        rows.set(1,new Sample(DAY+5000,23,2,300,4000,0,0,false));
        assertEquals(0,briefSwitches(sessions(rows,false,DAY+10000),1));
    }
}
