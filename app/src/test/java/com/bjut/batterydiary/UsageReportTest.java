package com.bjut.batterydiary;

import org.junit.Test;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static com.bjut.batterydiary.Analysis.MINUTE;
import static com.bjut.batterydiary.UsageReport.*;
import static org.junit.Assert.*;

public class UsageReportTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDate DATE = LocalDate.of(2026, 12, 26);
    private static final long ZERO = DATE.atStartOfDay(ZONE).toInstant().toEpochMilli();
    private static final long NINE = ZERO + 9 * Analysis.HOUR;
    private static final Range TODAY = new Range(null, DAY, ZERO + 22 * Analysis.HOUR, ZONE);
    private Sample s(long time, int level, int screen, int source, boolean boundary) {
        return new Sample(time, level, source, 0, 0, 0, 0, boundary, screen);
    }
    private Sample on(long time, int level) { return s(time, level, Sample.UNLOCKED, 0, false); }
    private UsageReport report(List<Sample> samples, Span... spans) {
        return new UsageReport(TODAY, samples, Arrays.asList(spans));
    }
    @Test public void ninetyMinuteGameAndSecondSessionShowBothPercentages() {
        List<Sample> samples = new ArrayList<>();
        for (int i = 0; i <= 90; ++i) samples.add(on(NINE + i * MINUTE, 95 - 22*i/90));
        long second = NINE + 5 * Analysis.HOUR;
        samples.add(s(second, 68, Sample.UNLOCKED, 0, true));
        samples.add(on(second + 10 * MINUTE, 65));
        samples.add(s(second + 20 * MINUTE, 63, Sample.OFF, 0, false));
        samples.add(on(second + 30 * MINUTE, 60));
        UsageReport r = report(samples, new Span(NINE, NINE+90*MINUTE, "game"),
                new Span(second, second+20*MINUTE, "game"));
        App game = r.apps.get(0);
        assertEquals(110 * MINUTE, game.used);
        assertEquals(2, game.groups.size());
        assertEquals(NINE + 90 * MINUTE, game.groups.get(0).end);
        assertEquals(22, game.groups.get(0).drop, .0001);
        assertEquals(27, game.drop, .0001);
        assertEquals(30, r.total.drop, .0001);
        assertEquals(90, game.share(r.total.drop), .0001);
        assertEquals(3, r.total.offDrop, .0001);
    }
    @Test public void shortChatBreakIsGroupedButNeverChargedToGame() {
        UsageReport r = report(Arrays.asList(on(NINE, 80), on(NINE+2*MINUTE, 78)),
                new Span(NINE, NINE+MINUTE, "game"), new Span(NINE+MINUTE, NINE+90000, "chat"),
                new Span(NINE+90000, NINE+2*MINUTE, "game"));
        App game = r.apps.get(0);
        assertEquals(1, game.groups.size());
        assertEquals(2, game.groups.get(0).parts.size());
        assertEquals(90000, game.used);
        assertEquals(1.5, game.drop, .0001);
        assertEquals(.5, r.apps.get(1).drop, .0001);
        assertEquals(r.total.unlocked, r.identified);
        assertEquals(r.total.drop, r.attributed, .0001);
    }
    @Test public void treatsChargingAsTimeOnlyAndSplitsOnLock() {
        UsageReport r = report(Arrays.asList(on(NINE, 90), s(NINE+MINUTE, 89, Sample.UNLOCKED, 1, false),
                s(NINE+2*MINUTE, 87, Sample.LOCKED, 0, false), on(NINE+3*MINUTE, 86), on(NINE+4*MINUTE,85)),
                new Span(NINE, NINE+4*MINUTE, "game"));
        App game = r.apps.get(0);
        assertEquals(3*MINUTE, game.used);
        assertEquals(MINUTE, game.plugged);
        assertEquals(2, game.drop, .001);
        assertEquals(2, game.groups.size());
        assertEquals(2, game.groups.get(0).parts.size());
        assertEquals(MINUTE, r.total.charging);
        assertEquals(1, r.total.lockedDrop, .001);
        assertEquals(3, r.total.drop, .001);
    }
    @Test public void noDoubleCountingOverlapsOrInventingUnknownAppTime() {
        UsageReport r = report(Arrays.asList(on(NINE, 90), on(NINE+5*MINUTE,85)),
                new Span(NINE, NINE+3*MINUTE, "a"), new Span(NINE+MINUTE, NINE+4*MINUTE, "b"));
        assertEquals(4*MINUTE, r.identified);
        assertEquals(4, r.attributed, .001);
        assertEquals(MINUTE, r.apps.get(1).used);
        assertEquals(5, r.total.litDrop, .001);
    }
    @Test public void gapsRestartsAndLegacyReadingsAreNotScreenTime() {
        UsageReport r = report(Arrays.asList(s(NINE, 99, Sample.UNKNOWN, 0, false), on(NINE+MINUTE,90),
                s(NINE+2*MINUTE,80,Sample.UNLOCKED,0,true), on(NINE+20*MINUTE,70), on(NINE+21*MINUTE,70)),
                new Span(NINE, NINE+21*MINUTE, "game"));
        assertEquals(MINUTE, r.total.covered);
        assertEquals(MINUTE, r.total.unlocked);
        assertEquals(0, r.total.drop, .001);
        assertTrue(Double.isNaN(r.apps.get(0).share(r.total.drop)));
    }
    @Test public void midnightSplitsLossAndSessionsAcrossLocalDays() {
        List<Sample> samples = Arrays.asList(on(ZERO-MINUTE, 90), on(ZERO+MINUTE, 88));
        Span game = new Span(ZERO-MINUTE, ZERO+MINUTE, "game");
        UsageReport r = report(samples, game);
        assertEquals(MINUTE, r.total.unlocked);
        assertEquals(1, r.apps.get(0).drop, .0001);
        Range week = new Range(DATE, WEEK, TODAY.to, ZONE);
        r = new UsageReport(week, samples, Collections.singletonList(game));
        assertEquals(2, r.days.size());
        assertEquals(2, r.apps.get(0).groups.size());
        assertEquals(1, r.days.get(DATE.minusDays(1)).drop, .001);
        assertEquals(2, r.total.drop, .001);
    }
    @Test public void coverageUsesElapsedTimeAndNeverCreditsGapsOrStopsToApps() {
        Range firstHour = new Range(null, DAY, ZERO + Analysis.HOUR, ZONE);
        List<Sample> rows = Arrays.asList(on(ZERO, 90), on(ZERO+15*MINUTE, 88),
                on(ZERO+40*MINUTE, 82), on(ZERO+55*MINUTE, 80),
                s(ZERO+60*MINUTE, 75, Sample.UNLOCKED, 0, true));
        UsageReport report = new UsageReport(firstHour, rows,
                Collections.singletonList(new Span(ZERO, firstHour.to, "game")));
        assertEquals(50, report.coverage(), .001);
        assertEquals(55*MINUTE, report.recordingTime());
        assertEquals(30*MINUTE, report.delayedTime);
        assertEquals(25*MINUTE, report.interruptedTime);
        assertEquals(100d*30/55, report.recordingCoverage(), .001);
        assertEquals(1, report.longGaps);
        assertEquals(6, report.gapNetDrop);
        assertEquals(4, report.total.drop, .001);
        assertEquals(4, report.attributed, .001);
        assertEquals(30*MINUTE, report.identified);
        assertEquals(8, report.total.litRate(), .001);
        assertTrue(Double.isNaN(UsageReport.summary(new Range(null, DAY, ZERO, ZONE), rows).coverage()));
    }
    @Test public void recordingCoverageExcludesTimeBeforeStartAndIgnoresSinglePointSessions() {
        Range evening = new Range(null, DAY, ZERO + 21*Analysis.HOUR, ZONE);
        long start = evening.to - Analysis.HOUR;
        List<Sample> rows = new ArrayList<>();
        rows.add(s(NINE, 90, Sample.OFF, 0, true));
        rows.add(s(start, 60, Sample.UNLOCKED, 0, true));
        assertTrue(Double.isNaN(UsageReport.summary(evening, rows).recordingCoverage()));
        for (int i=1; i<=60; ++i) rows.add(on(start + i*MINUTE, 60));
        UsageReport r = UsageReport.summary(evening, rows);
        assertEquals(100, r.recordingCoverage(), .0001);
        assertEquals(100d/21, r.coverage(), .0001);
        assertEquals(Analysis.HOUR, r.recordingTime());
        assertEquals(0, r.interruptedTime + r.delayedTime);
    }
    @Test public void cadenceUsesOriginalSpacingButClipsDurationsAtMidnightAndSkipsRestarts() {
        List<Sample> rows = Arrays.asList(on(ZERO-10*MINUTE, 80), on(ZERO+10*MINUTE, 79),
                on(ZERO+13*MINUTE, 79), on(ZERO+15*MINUTE, 78),
                s(NINE, 72, Sample.UNLOCKED, 0, true), on(NINE+15*MINUTE, 71));
        UsageReport r = report(rows, new Span(ZERO, ZERO+10*MINUTE, "video", true));
        assertEquals(10*MINUTE, r.interruptedTime);
        assertEquals(18*MINUTE, r.delayedTime);
        assertEquals(1, r.interruptions);
        assertEquals(2, r.delays);
        assertSame(rows.get(0), r.longestFrom);
        assertSame(rows.get(1), r.longestTo);
        assertEquals(20*MINUTE, r.total.covered);
        assertEquals(30*MINUTE, r.recordingTime());
        assertEquals(100d*20/30, r.recordingCoverage(), .001);
        assertEquals(0, r.longGaps);
        assertEquals(0, r.gapNetDrop);
        assertEquals(10*MINUTE, r.total.recovered);
    }
    @Test public void recoveryCountsTimeButNeverLossOrCoverageAndCannotDoubleCount() {
        long start = NINE + 5*MINUTE, end = NINE + 30*MINUTE;
        List<Sample> rows = Arrays.asList(on(NINE, 80), on(start, 79), on(end, 70), on(end+5*MINUTE, 69));
        Span recovered = new Span(start, end, "video", true);
        UsageReport r = report(rows, new Span(NINE, end+5*MINUTE, "video"), recovered, recovered);
        assertEquals(35*MINUTE, r.total.unlocked);
        assertEquals(25*MINUTE, r.total.recovered);
        assertEquals(10*MINUTE, r.total.covered);
        assertEquals(12, r.total.litRate(), .001);
        assertEquals(9, r.gapNetDrop);
        assertEquals(2, r.total.drop, .001);
        assertEquals(2, r.attributed, .001);
        assertEquals(35*MINUTE, r.identified);
        App video = r.apps.get(0);
        assertEquals(3, video.groups.size());
        assertEquals(10*MINUTE, video.measuredDischarge());
        assertEquals(25*MINUTE, video.groups.get(1).recovered);
        assertEquals(35*MINUTE, video.used);
    }
    @Test public void recoveryOnlyCrossesMidnightWithoutCreatingMeterChangesOrPlugTime() {
        long a = ZERO - 20*MINUTE, b = ZERO + 10*MINUTE;
        List<Sample> rows = Arrays.asList(s(a, 80, Sample.UNLOCKED, 1, true), on(b, 76));
        List<Span> recovered = Collections.singletonList(new Span(a, b, "video", true));
        UsageReport r = new UsageReport(TODAY, rows, recovered);
        assertTrue(r.total.hasData());
        assertEquals(0, r.coverage(), 0);
        assertEquals(0, r.total.charging + r.total.discharging);
        assertEquals(0, r.gapNetDrop);
        assertEquals(10*MINUTE, r.total.unlocked);
        assertEquals(0, r.apps.get(0).measuredDischarge());
        assertEquals(r.total.unlocked, new Journal.Overview(rows, TODAY, Analysis.HOUR, recovered).today.total.unlocked);
        UsageReport week = new UsageReport(new Range(DATE, WEEK, TODAY.to, ZONE), rows, recovered);
        assertEquals(20*MINUTE, week.days.get(DATE.minusDays(1)).recovered);
        assertEquals(10*MINUTE, week.days.get(DATE).recovered);
        assertEquals(2, week.apps.get(0).groups.size());
        assertEquals(0, week.attributed, 0);
    }
    @Test public void fieldGapIntervalsStayUnmeasuredAndNeverBridgeAStop() {
        long[] gaps = {1466138, 7236723, 1097660, 969613, 1181173};
        long time = NINE, total = 0;
        List<Sample> rows = new ArrayList<>();
        rows.add(on(time, 80));
        for (long ms : gaps) {
            total += ms;
            time += ms;
            rows.add(on(time, 70));
        }
        rows.add(s(time + 20*MINUTE, 60, Sample.UNLOCKED, 0, true));
        UsageReport r = report(rows, new Span(NINE, time, "do-not-extrapolate"),
                new Span(time, time + 20*MINUTE, "stopped", true));
        assertEquals(5, r.longGaps);
        assertEquals(total, r.gapDuration);
        assertEquals(time, r.lastGapEnd);
        assertFalse(r.total.hasData());
        assertTrue(r.apps.isEmpty());
    }
    @Test public void overnightGapIsNetChangeOnlyAndNotSplitAcrossDaysOrStops() {
        Range night = TODAY.lastNight();
        List<Sample> rows = Arrays.asList(s(night.from, 85, Sample.OFF, 0, true),
                s(night.to, 77, Sample.OFF, 0, false));
        assertEquals(8*Analysis.HOUR, night.to-night.from);
        UsageReport r = UsageReport.summary(night, rows);
        assertEquals(8, r.gapNetDrop);
        assertEquals(0, r.total.covered);
        assertEquals(0, r.total.offDrop, 0);
        assertEquals(0, UsageReport.summary(TODAY, rows).longGaps);
        assertEquals(0, UsageReport.summary(night, Arrays.asList(rows.get(0),
                s(night.to, 77, Sample.OFF, 0, true))).longGaps);
        assertEquals(-3, UsageReport.summary(night, Arrays.asList(rows.get(0),
                s(night.to, 88, Sample.OFF, 0, false))).gapNetDrop);
        assertEquals(NINE-6*Analysis.HOUR, new Range(null, DAY, NINE-6*Analysis.HOUR, ZONE).lastNight().to);
    }
    @Test public void screenOffRateExcludesChargingLockAndShortObservations() {
        List<Sample> rows = new ArrayList<>();
        for (int i=0; i<=6; ++i) rows.add(s(ZERO+15*i*MINUTE, 90-i,
                i == 5 ? Sample.LOCKED : Sample.OFF, i == 4 ? 1 : 0, i==0));
        Totals t = UsageReport.summary(TODAY.lastNight(), rows).total;
        assertEquals(Analysis.HOUR, t.offBattery);
        assertEquals(4, t.offRate(), .001);
        assertEquals(1, t.lockedDrop, .001);
        assertTrue(Double.isNaN(t.litRate()));
        assertTrue(Double.isNaN(UsageReport.summary(TODAY, rows.subList(0, 4)).total.offRate()));
    }
    @Test public void homeUsesOnlyRecentReadingsForTheChartAndAllOfTodayForTotals() {
        List<Sample> rows = new ArrayList<>(Arrays.asList(on(NINE, 90), on(NINE+10*MINUTE, 89),
                on(TODAY.to-10*MINUTE, 75), on(TODAY.to, 72)));
        Journal.Overview home = new Journal.Overview(rows, TODAY, 6*Analysis.HOUR);
        assertEquals(2, home.recent.size());
        assertEquals(20*MINUTE, home.today.total.unlocked);
        assertEquals(4, home.today.total.drop, .001);
        assertEquals(14, home.today.gapNetDrop);
    }
    @Test public void comparisonIncludesTodayAndWeightsByTimeNotByDailyAverages() {
        long earlier = NINE-8*Analysis.DAY;
        Journal.Comparison c = new Journal.Comparison(Arrays.asList(
                on(earlier, 80), on(earlier+10*MINUTE, 77),
                s(NINE, 70, Sample.UNLOCKED, 0, true), on(NINE+15*MINUTE, 69),
                on(NINE+30*MINUTE, 68)), TODAY);
        assertEquals(1, c.week.days.size());
        assertEquals(2, c.month.days.size());
        assertEquals(4, c.week.total.litRate(), .001);
        assertEquals(7.5, c.month.total.litRate(), .001);
        assertEquals(0, c.month.longGaps);
    }
    @Test public void calendarUsesLocalMidnightsAndThirtyDayLimit() {
        Range week = new Range(DATE, WEEK, TODAY.to, ZONE);
        assertEquals(LocalDate.of(2026,12,21), week.first);
        assertEquals(DATE, week.last);
        Range month = new Range(DATE.minusMonths(1), MONTH, TODAY.to, ZONE);
        assertEquals(DATE.minusDays(29), month.first);
        assertTrue(month.clipped);
        assertEquals(LocalDate.of(2026,11,30), month.last);
        ZoneId ny = ZoneId.of("America/New_York");
        LocalDate dst = LocalDate.of(2026, 3, 8);
        Range day = new Range(dst, DAY, dst.plusDays(1).atStartOfDay(ny).toInstant().toEpochMilli(), ny);
        assertEquals(23 * Analysis.HOUR, day.to - day.from);
        assertEquals(7 * Analysis.HOUR, day.lastNight().to - day.lastNight().from);
        assertEquals((7 * 24 - 1) * Analysis.HOUR, day.to - day.recentDays(7).from);
        assertEquals(dst.minusDays(29), day.recentDays(30).first);
        Range after = new Range(dst.plusDays(1), DAY, day.to + Analysis.HOUR, ny);
        assertEquals(after.from, after.previousWeek().to);
        assertEquals(167 * Analysis.HOUR, after.from - after.previousWeek().from);
        assertEquals(dst, after.previousWeek().last);
    }
    @Test public void dailyBaselineExcludesSelectedDayAndOlderDaysAndWeightsValidTime() {
        List<Sample> rows = new ArrayList<>();
        for (int ago : new int[]{8, 7, 5, 3, 2, 1, 0}) {
            long start = NINE - ago*Analysis.DAY;
            int minutes = ago == 2 ? 5 : ago == 5 ? 15 : 10;
            rows.add(s(start, 90, Sample.UNLOCKED, ago == 1 ? 1 : 0, true));
            int loss = ago == 7 || ago == 3 ? 1 : ago == 5 ? 3 : 9;
            rows.add(on(start + minutes*MINUTE, 90-loss));
            long night = start + Analysis.HOUR;
            for (int i=0; i<=4; i++) rows.add(s(night+i*15*MINUTE, 80-i/4, Sample.OFF, 0, i==0));
        }
        UsageReport day = report(rows, new Span(NINE, NINE+10*MINUTE, "app"));
        DailyReport report = new DailyReport(day, rows);
        assertEquals(5d*60/35, report.previousLit, .001);
        assertEquals(1, report.previousOff, .001);
        assertEquals(54, day.total.litRate(), .001);
        assertSame(day.apps.get(0), report.leadingApp);
    }
    @Test public void dailyReportDoesNotRankPluggedUseOrFillIncompleteBaseline() {
        List<Sample> rows = new ArrayList<>();
        for (int ago = 2; ago >= 0; ago--) {
            long start = NINE - ago*Analysis.DAY;
            rows.add(s(start, 75, Sample.UNLOCKED, ago == 0 ? 1 : 0, true));
            rows.add(on(start + 15*MINUTE, 73));
            rows.add(on(start + 60*MINUTE, 65));
        }
        UsageReport day = report(rows, new Span(NINE, NINE+60*MINUTE, "app"));
        DailyReport report = new DailyReport(day, rows);
        assertNull(report.leadingApp);
        assertEquals(1, day.longGaps);
        assertTrue(Double.isNaN(report.previousLit));
        assertTrue(Double.isNaN(report.previousOff));
    }
    @Test public void aBriefSwitchAtAnIntegerDropDoesNotTakeTheWholePercent() {
        List<Sample> samples = Arrays.asList(on(NINE, 80), on(NINE+MINUTE, 80),
                on(NINE+2*MINUTE, 80), on(NINE+3*MINUTE, 80), on(NINE+4*MINUTE, 79));
        long end = NINE+4*MINUTE;
        UsageReport r = report(samples, new Span(NINE, end-30000, "game"), new Span(end-30000, end, "chat"));
        assertEquals(.875, r.apps.get(0).drop, .0001);
        assertEquals(.125, r.apps.get(1).drop, .0001);
        assertEquals(1, r.attributed, .0001);
        assertEquals(1, r.total.drop, .0001);
    }
    @Test public void smoothingStopsAtPowerScreenAndRecordingBoundaries() {
        List<Sample> samples = Arrays.asList(on(NINE, 80), s(NINE+MINUTE, 80, Sample.UNLOCKED, 0, true),
                on(NINE+2*MINUTE, 79), s(NINE+3*MINUTE, 79, Sample.UNLOCKED, 1, false),
                on(NINE+4*MINUTE, 79), on(NINE+5*MINUTE, 78), s(NINE+6*MINUTE, 78, Sample.OFF, 0, false),
                on(NINE+7*MINUTE, 77), on(NINE+8*MINUTE, 77));
        UsageReport r = report(samples, new Span(NINE, NINE+2*MINUTE, "a"),
                new Span(NINE+2*MINUTE, NINE+4*MINUTE, "b"), new Span(NINE+4*MINUTE, NINE+8*MINUTE, "c"));
        assertEquals(3, r.total.drop, .0001);
        assertEquals(2, r.attributed, .0001);
        assertEquals(1, r.total.offDrop, .0001);
        assertEquals(0, r.apps.get(2).drop, .0001);
    }
    @Test public void twoMinuteBreakMergesButOneExtraMillisecondStartsANewGroup() {
        UsageReport r = report(Arrays.asList(on(NINE, 80), on(NINE+7*MINUTE, 73)),
                new Span(NINE, NINE+MINUTE, "game"), new Span(NINE+MINUTE, NINE+3*MINUTE, "chat"),
                new Span(NINE+3*MINUTE, NINE+4*MINUTE, "game"),
                new Span(NINE+6*MINUTE+1, NINE+7*MINUTE, "game"));
        App game = r.apps.get(0);
        assertEquals(2, game.groups.size());
        assertEquals(2, game.groups.get(0).parts.size());
        assertEquals(2*MINUTE, game.groups.get(0).used);
        assertEquals(2, game.groups.get(0).drop, .0001);
        assertEquals(2*MINUTE, r.apps.get(1).used);
        assertEquals(2, r.apps.get(1).drop, .0001);
        assertEquals(3*MINUTE-1, game.used);
        assertEquals(3 - 1d/MINUTE, game.drop, .000001);
    }
    @Test public void repeatedShortSwitchesDoNotMergeAcrossARecordingRestart() {
        UsageReport r = report(Arrays.asList(on(NINE,80),on(NINE+6*MINUTE,78),
                s(NINE+7*MINUTE,77,Sample.UNLOCKED,0,true),on(NINE+8*MINUTE,76)),
                new Span(NINE, NINE+MINUTE, "video"), new Span(NINE+150000, NINE+210000, "video"),
                new Span(NINE+5*MINUTE,NINE+8*MINUTE,"video"));
        App video = r.apps.get(0);
        assertEquals(2,video.groups.size());
        assertEquals(3,video.groups.get(0).parts.size());
        assertEquals(4*MINUTE,video.used);
        assertEquals(2,video.drop,.0001);
    }

    @Test public void midnightIsAnIntervalEndButNotYesterdaysLastSample() {
        long midnight = ZERO + Analysis.DAY;
        List<Sample> rows = Arrays.asList(on(midnight-MINUTE,72),on(midnight,71),on(midnight+MINUTE,70));
        UsageReport past = summary(new Range(DATE,DAY,midnight+MINUTE,ZONE),rows);
        UsageReport live = summary(new Range(null,DAY,midnight+MINUTE,ZONE),rows);
        assertEquals(midnight-MINUTE,past.lastSample);
        assertEquals(midnight+MINUTE,live.lastSample);
        assertEquals(MINUTE,past.total.covered);
        assertEquals(MINUTE,live.total.covered);
        assertEquals(2,past.total.drop+live.total.drop,.001);
        assertEquals(midnight,summary(new Range(null,DAY,midnight,ZONE),rows).lastSample);
    }
}
