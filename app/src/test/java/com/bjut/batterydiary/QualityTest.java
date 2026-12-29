package com.bjut.batterydiary;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;
import static com.bjut.batterydiary.Analysis.*;
import static com.bjut.batterydiary.RecordingQuality.*;
import static org.junit.Assert.*;

public class QualityTest {
    private static final long START = 20_000L * DAY;
    private static final UsageReport.Range DAY_RANGE = new UsageReport.Range(null, UsageReport.DAY,
            START + 4 * HOUR, ZoneId.of("UTC"));
    private Sample p(int minutes, int level, int source, boolean boundary) {
        return new Sample(START + minutes * MINUTE, level, source, 310, 3950, 0, 0, boundary, Sample.UNLOCKED);
    }
    private Sample p(int minute) { return p(minute, 83, 0, false); }
    private Trace trace(int marker) { return new Trace(false, 1, marker, -1); }

    private void checkTimeline(RecordingQuality q) {
        long t = q.report.range.from;
        long[] durations = new long[State.values().length];
        for (Span s : q.spans) {
            assertEquals(t, s.start);
            assertTrue(s.end > t);
            durations[s.state.ordinal()] += s.end-t;
            t = s.end;
        }
        assertEquals(q.report.range.to, t);
        assertEquals(q.report.total.covered - q.report.delayedTime, durations[State.NORMAL.ordinal()]);
        assertEquals(q.report.delayedTime, durations[State.DELAY.ordinal()]);
        assertEquals(q.report.interruptedTime, durations[State.GAP.ordinal()]);
    }

    @Test public void clipsByDayWithoutTreatingRecoveredAppTimeAsASample() {
        List<Sample> rows = Arrays.asList(p(-19), p(1), p(3), p(6), p(21), p(22), p(23));
        List<Trace> traces = Arrays.asList(null, null, new Trace(true, 2, NONE, -1),
                new Trace(true, 2, NONE, 2*MINUTE), null, null, trace(NONE));
        RecordingQuality q = new RecordingQuality(DAY_RANGE, rows, traces,
                Collections.singletonList(new UsageReport.Span(START, START+MINUTE,"",true)));
        checkTimeline(q);
        assertEquals(6, q.saved);
        assertEquals(2, q.automatic);
        assertEquals(3, q.unknown);
        assertEquals(6, q.intervals);
        assertEquals(42*MINUTE, q.intervalSum);
        assertEquals(MINUTE, q.report.total.recovered);
        assertEquals(MINUTE, q.report.interruptedTime);
        assertEquals(18*MINUTE, q.report.delayedTime);
        assertEquals(22*MINUTE, q.report.total.covered);
        assertEquals(Evidence.SLEEP, q.incidents.get(1).evidence);
        assertEquals(Evidence.UNKNOWN, q.incidents.get(2).evidence);
    }

    @Test public void separateSessionsAndSinglePointsDoNotCreateGapsOrPowerLoss() {
        List<Sample> rows = Arrays.asList(p(5),p(6),p(40,80,0,true),p(70,75,0,true),p(80,70,0,true),p(81));
        RecordingQuality q = new RecordingQuality(DAY_RANGE, rows, Arrays.asList(trace(NONE),trace(MANUAL),
                trace(RESTART),new Trace(false,2,RESUME,-1),new Trace(true,2,WRITE_ERROR,-1),trace(FINISHED)), Collections.emptyList());
        checkTimeline(q);
        assertEquals(0, q.report.interruptions);
        assertEquals(0, q.report.total.drop, .001);
        assertEquals(2*MINUTE, q.report.total.covered);
        assertEquals(4, q.incidents.size());
        assertEquals(Evidence.MANUAL_STOP, q.incidents.get(0).evidence);
        assertEquals(Evidence.REBOOT, q.incidents.get(1).evidence);
        assertEquals(Evidence.WRITE_FAILED, q.incidents.get(2).evidence);
        assertEquals(Evidence.SERVICE_END, q.incidents.get(3).evidence);
    }

    @Test public void clockRollbackEmptyAndDstDaysNeverDoubleCount() {
        List<Sample> rows = Arrays.asList(p(5),p(7),p(4),p(6),p(10),p(100),p(101));
        checkTimeline(new RecordingQuality(DAY_RANGE,rows,Collections.nCopies(rows.size(),null),Collections.emptyList()));
        ZoneId zone = ZoneId.of("America/New_York");
        LocalDate day = LocalDate.of(2026,3,8);
        UsageReport.Range spring = new UsageReport.Range(day, UsageReport.DAY,day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(),zone);
        assertEquals(23*HOUR, spring.to-spring.from);
        RecordingQuality q = new RecordingQuality(spring, Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
        checkTimeline(q);
        assertEquals(State.BLANK, q.spans.get(0).state);
        assertTrue(Double.isNaN(q.report.recordingCoverage()));
    }

    @Test public void checkpointWindowUsesElapsedTimeAndNeverHidesRetriesOrDueSamples() {
        SamplingStats stats = new SamplingStats();
        SamplingStats.Reading start = stats.record(START, 100, 100, "开启记录", true);
        assertFalse(stats.canMergeCheckpoint(101)); // 首次写入尚未成功
        stats.saved(start, false, START);
        assertTrue(stats.canMergeCheckpoint(2099));
        assertFalse(stats.canMergeCheckpoint(2100));
        stats.invalidReading();
        assertFalse(stats.canMergeCheckpoint(2099));
        SamplingStats.Reading recent = stats.record(START + MINUTE - 1, 99 + MINUTE, 99 + MINUTE, "界面切换", true);
        stats.saved(recent, false, recent.time);
        assertTrue(stats.canMergeCheckpoint(99 + MINUTE));
        assertFalse(stats.canMergeCheckpoint(100 + MINUTE)); // 上一秒切换过界面也不能推迟自动采样
        stats.record(START + MINUTE, 100 + MINUTE, 100 + MINUTE, "定时采样", false);
        stats.failed(START + MINUTE);
        assertFalse(stats.canMergeCheckpoint(101 + MINUTE));
    }

    @Test public void wallClockCorrectionIsNotReportedAsDeepSleep() {
        SamplingStats stats = new SamplingStats();
        SamplingStats.Reading a = stats.record(START,0,0,"开启记录",true);
        stats.saved(a,false,START);
        assertEquals(-1, stats.trace(stats.record(START+HOUR,5*MINUTE,MINUTE,"后台",false)).asleep);
        assertEquals(4*MINUTE, stats.trace(stats.record(START+5*MINUTE,5*MINUTE,MINUTE,"后台",false)).asleep);
    }

    private List<Sample> discharging(int length) {
        List<Sample> rows = new ArrayList<>();
        for (int i=0; i<=length; i++) rows.add(p(i, i<=10 ? 90-i/5 : 88-(i-10)/10, 0, i==0));
        return rows;
    }
    @Test public void forecastsUseThePastOnlyAndRequireAMeasuredTarget() {
        List<Sample> rows = discharging(130);
        ForecastReview r = new ForecastReview(rows,START+130*MINUTE);
        assertEquals(2, r.hour.trials.size());
        assertEquals(1, r.twoHours.trials.size());
        assertEquals(76, r.hour.trials.get(0).predicted, 0);
        assertEquals(82, r.hour.trials.get(0).actual, 0);
        assertEquals(64, r.twoHours.trials.get(0).predicted, 0);
        assertEquals(12, r.twoHours.meanError(), 0);
        // 删去目标后的两分钟容差窗口。下一个可用起点在第 73 分钟，到结尾只剩 57 分钟。
        rows.subList(70,73).clear();
        r = new ForecastReview(rows,START+130*MINUTE);
        assertTrue(r.hour.trials.isEmpty());
        assertEquals(1, r.twoHours.trials.size());
        assertEquals(1, r.factor, 0);
        rows = discharging(72);
        rows.subList(70,72).clear();
        assertEquals(1, new ForecastReview(rows,START+72*MINUTE).hour.trials.size());
    }
    @Test public void noForecastOverRestartRechargeRecoveryOrLongGap() {
        for (Sample replacement : Arrays.asList(p(42,85,0,true),p(42,85,1,false),p(42,90,0,false),null)) {
            List<Sample> rows = discharging(75);
            if (replacement == null) rows.subList(31,47).clear(); else rows.set(42,replacement);
            ForecastReview r = new ForecastReview(rows,START+75*MINUTE);
            assertTrue(r.hour.trials.isEmpty());
            assertTrue(Double.isNaN(r.hour.meanError()));
        }
    }
    @Test public void chargingEndsAtFirstFullAndRequiresCredibleEndpoint() {
        List<Sample> rows = new ArrayList<>();
        for (int i=0;i<=35;i++) rows.add(p(i,Math.min(100,70+i),1,false));
        ForecastReview r = new ForecastReview(rows,START+35*MINUTE);
        assertEquals(1, r.full.trials.size());
        assertEquals(25,r.full.trials.get(0).actual,0);
        assertEquals(25,r.full.trials.get(0).predicted,0);
        rows.subList(28,30).clear();
        assertTrue(new ForecastReview(rows,START+35*MINUTE).full.trials.isEmpty());
        rows.subList(26,rows.size()).clear();
        assertTrue(new ForecastReview(rows,START+35*MINUTE).full.trials.isEmpty());
    }
    @Test public void calibrationIsBoundedAndRejectedIfLaterExamplesDisagree() {
        List<ForecastReview.Trial> rows = new ArrayList<>();
        for (int i=0;i<9;i++) {
            int m = i*420;
            rows.add(new ForecastReview.Trial(p(m),p(m+60),73,68));
        }
        assertEquals(1,ForecastReview.calibration(rows.subList(0,7)),0);
        assertEquals(1.15,ForecastReview.calibration(rows),.0001);
        for (int i=6;i<9;i++) rows.set(i,new ForecastReview.Trial(p(i*420),p(i*420+60),73,76));
        assertEquals(1,ForecastReview.calibration(rows),0);
        List<Sample> run = discharging(10);
        RuntimeForecast forecast = new RuntimeForecast(new Session(run,true),1.15);
        assertEquals(12,forecast.lit.rate(),.001);
        assertEquals(13.8,forecast.mixed.rate(),.001);
        assertEquals(Math.round(88 * (double)HOUR/13.8), forecast.mixed.remaining(88));
    }
    @Test public void weekWithDenseReadingsRequiresBoundedWorkAndStorage() {
        int[] reads = {0};
        List<Sample> samples = new java.util.AbstractList<Sample>() {
            @Override public int size() { return 7*24*60*3; }
            @Override public Sample get(int i) {
                reads[0]++;
                return pSeconds(i*20);
            }
            private Sample pSeconds(int seconds) {
                return new Sample(START+seconds*1000L,85,0,0,0,0,0,false,Sample.OFF);
            }
        };
        ForecastReview review = new ForecastReview(samples,START+7*DAY);
        assertTrue(review.hour.trials.isEmpty());
        assertTrue("reads: "+reads[0], reads[0] < samples.size()*100);
    }

    @Test public void unknownBoundariesRemainVisibleAndClipToTheSelectedDay() {
        List<Sample> rows = Arrays.asList(p(-5),p(10,83,0,true),p(11),p(90,83,0,true),p(91),
                new Sample(START+91*MINUTE+58474,83,0,310,3950,0,0,true,Sample.UNLOCKED),p(93));
        RecordingQuality q = new RecordingQuality(DAY_RANGE,rows,Collections.nCopies(rows.size(),null),Collections.emptyList());
        checkTimeline(q);
        assertEquals(3,q.report.boundaryCount);
        assertEquals(89*MINUTE+58474,q.report.boundaryTime);
        assertEquals(3,q.incidents.size());
        for (Span s : q.incidents) {
            assertEquals(State.BLANK,s.state);
            assertEquals(Evidence.UNKNOWN,s.evidence);
        }
        assertEquals(0,q.beforeFirst);
        assertEquals(147*MINUTE,q.afterLast);
        assertEquals(0,q.report.interruptions);
        assertEquals(100,q.report.recordingCoverage(),.001);
        assertTrue(q.report.coverage()<2);
    }
}
