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
    @Test public void oneMinuteIsIncludedInDisplayGroupingButNotInUsageTime() {
        UsageReport r = report(Arrays.asList(on(NINE, 80), on(NINE+6*MINUTE, 79)),
                new Span(NINE, NINE+MINUTE, "game"), new Span(NINE+2*MINUTE, NINE+3*MINUTE, "game"),
                new Span(NINE+4*MINUTE+1, NINE+5*MINUTE, "game"));
        App game = r.apps.get(0);
        assertEquals(2, game.groups.size());
        assertEquals(2, game.groups.get(0).parts.size());
        assertEquals(3*MINUTE-1, game.used);
        assertEquals(.5, game.drop, .0001);
    }
}
