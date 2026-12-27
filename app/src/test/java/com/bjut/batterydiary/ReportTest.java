package com.bjut.batterydiary;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;
import static com.bjut.batterydiary.Analysis.HOUR;
import static com.bjut.batterydiary.Analysis.MINUTE;
import static com.bjut.batterydiary.UsageReport.*;
import static com.bjut.batterydiary.StandbyReport.Status;
import static org.junit.Assert.*;

public class ReportTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDate MONDAY = LocalDate.of(2026,12,21);
    private static final long START = MONDAY.atStartOfDay(ZONE).toInstant().toEpochMilli();
    private static final Range DAY_RANGE = new Range(null,DAY,START+12*HOUR,ZONE);

    private Sample point(long t, int level, int screen, int plug, boolean boundary) {
        return new Sample(t,level,plug,300,3900,0,0,boundary,screen);
    }
    @Test public void rankingUsesOnlyMeasuredUnpluggedTimeAndPreservesDailyLeader() {
        UsageReport report = UsageReport.summary(DAY_RANGE, Collections.emptyList());
        App most = new App("耗电最多"), fast = new App("最快"), tie = new App("并列"), flat = new App("零掉电");
        App shortRun = new App("不足十分钟"), plugged = new App("仅充电"), recovered = new App("仅补录");
        most.add(0,30*MINUTE,false,4,0,0,false);
        fast.add(0,5*MINUTE,false,1,0,0,false);
        fast.add(7*MINUTE,12*MINUTE,false,1,0,0,false);
        fast.add(12*MINUTE,22*MINUTE,true,0,0,0,false);
        fast.add(22*MINUTE,32*MINUTE,false,0,0,0,true);
        tie.add(0,10*MINUTE,false,2,0,0,false);
        flat.add(0,10*MINUTE,false,0,0,0,false);
        shortRun.add(0,10*MINUTE-1,false,3,0,0,false);
        plugged.add(0,2*HOUR,true,0,0,0,false);
        recovered.add(0,HOUR,false,0,0,0,true);
        List<App> original = Arrays.asList(most,shortRun,fast,tie,plugged,recovered,flat);
        report.apps.addAll(original);
        assertEquals(12,fast.dischargeRate(),.0001);
        assertEquals(0,flat.dischargeRate(),0);
        for (App app : Arrays.asList(shortRun,plugged,recovered)) assertTrue(Double.isNaN(app.dischargeRate()));
        assertEquals(Arrays.asList(fast,tie,most,flat,shortRun,plugged,recovered),report.ranked(Ranking.RATE));
        assertEquals(Arrays.asList(plugged,recovered,most,fast,tie,flat,shortRun),report.ranked(Ranking.TIME));
        assertEquals(original,report.ranked(Ranking.DROP));
        assertEquals(original,report.apps);
        assertSame(most,new DailyReport(report,Collections.emptyList()).leadingApp);
        assertEquals(2,fast.groups.size());
        assertEquals(3,fast.groups.get(0).parts.size());
    }

    @Test public void trendZoomClampsToDataAndRestoresOnlyAnOverlappingSelection() {
        List<Sample> samples = Arrays.asList(point(START+HOUR,80,Sample.OFF,0,false),
                point(START-2*HOUR,75,Sample.OFF,1,true)); // 回拨时间也要按时间极值确定视窗。
        TrendWindow all = new TrendWindow(samples,START-3*HOUR,START+2*HOUR,0,0);
        assertTrue(all.full());
        assertTrue(all.start < START-2*HOUR && all.end > START+HOUR);
        TrendWindow left = all.zoom(true,all.start);
        assertEquals(all.start,left.from);
        assertEquals(all.start,left.move(-1).from);
        assertTrue(left.move(1).from > left.from);
        TrendWindow right = all.zoom(true,all.end);
        for (int i=0;i<10;i++) right = right.zoom(true,all.end);
        assertEquals(15*MINUTE,right.to-right.from);
        assertEquals(all.end,right.move(1).to);
        assertTrue(right.reset().full());
        assertTrue(left.zoom(false,START).full());
        TrendWindow shifted = new TrendWindow(samples,START-2*HOUR,START+3*HOUR,left.from,left.to);
        assertEquals(START-2*HOUR,shifted.from);
        assertEquals(left.to-left.from,shifted.to-shifted.from);
        assertTrue(new TrendWindow(samples,START-3*HOUR,START+2*HOUR,START-7*HOUR,START-6*HOUR).full());
    }
    private void night(List<Sample> rows, int ago, int drop) {
        long start = DAY_RANGE.night(ago).from;
        for (int i=0; i<=32; i++) rows.add(point(start+i*15*MINUTE,90-drop*i/32,Sample.OFF,0,i==0));
    }
    private StandbyReport standby(int... drops) {
        List<Sample> rows = new ArrayList<>();
        for (int i=drops.length-1; i>=0; i--) night(rows,i,drops[i]);
        return new StandbyReport(DAY_RANGE,rows);
    }

    @Test public void nightMedianExcludesCurrentOlderNightsAndOutliers() {
        List<Sample> rows = new ArrayList<>();
        night(rows,8,60);
        night(rows,7,4);
        night(rows,5,6);
        night(rows,3,40);
        night(rows,1,2);
        night(rows,0,12);
        StandbyReport r = new StandbyReport(DAY_RANGE,rows);
        assertEquals(4,r.validNights);
        assertEquals(.625,r.baseline,.00001);
        assertEquals(1.5,r.nights[0].total.offRate(),.00001);
        assertEquals(Status.ELEVATED,r.status);
        assertEquals(8*HOUR,r.nights[0].total.offBattery);
        assertEquals(100,r.nights[7].coverage(),.001);
    }

    @Test public void bothAbsoluteAndRelativeIncreasesAreRequired() {
        assertEquals(Status.LEARNING,standby(24,4,4).status);
        assertEquals(Status.USUAL,standby(3,0,0,0).status); // 接近零时不能只比较倍数。
        assertEquals(Status.USUAL,standby(20,16,16,16).status); // 只多 25%。
        assertEquals(Status.ELEVATED,standby(12,8,8,8).status); // 正好多 0.5 且为 1.5 倍。
        assertEquals(Status.ELEVATED,standby(4,0,0,0).status);
    }

    @Test public void fastNightWindowsMatchFullScanForCrossingGapsPlateausAndClockChanges() {
        Range[] windows = new Range[8];
        for (int i=0; i<windows.length; i++) windows[i] = DAY_RANGE.night(i);
        List<Sample> rows = new ArrayList<>();
        long first = windows[7].from, last = windows[0].to;
        for (long time=first-7*MINUTE; time<=last+12*MINUTE; time+=13*MINUTE) {
            // 整个窗口没有采样，但两侧属于同一次记录，仍应识别贯穿一整晚的中断。
            if (time>=windows[3].from && time<=windows[3].to) continue;
            rows.add(point(time,90-(rows.size()/3)%60,Sample.OFF,0,rows.isEmpty()));
        }
        for (int pass=0; pass<2; pass++) {
            UsageReport[] batch = UsageReport.summaries(windows, rows);
            assertEquals(8*HOUR,batch[3].interruptedTime);
            for (int i=0; i<windows.length; i++) {
                UsageReport full = UsageReport.summary(windows[i],rows);
                assertEquals(full.total.offBattery,batch[i].total.offBattery);
                assertEquals(full.total.offDrop,batch[i].total.offDrop,0);
                assertEquals(full.interruptedTime,batch[i].interruptedTime);
                assertEquals(full.delayedTime,batch[i].delayedTime);
                assertEquals(full.lastSample,batch[i].lastSample);
                assertSame(full.longestFrom,batch[i].longestFrom);
            }
            Collections.swap(rows, 7, 12); // 模拟用户回拨时钟，不能强行对原始数据排序。
        }
    }

    @Test public void cancelledPageReadsDoNotRunAndCompletedReadsAreNotRepeated() {
        int[] calls = {0};
        Journal.PageRead discarded = new Journal.PageRead(() -> calls[0]++);
        discarded.cancel();
        discarded.run();
        assertEquals(0,calls[0]);
        Journal.PageRead selected = new Journal.PageRead(() -> calls[0]++);
        selected.run();
        selected.run();
        assertEquals(1,calls[0]);
    }

    @Test public void overnightDoesNotCountPluggedLockedOrInterruptedHours() {
        List<Sample> rows = new ArrayList<>();
        for (int ago=4; ago>=1; ago--) night(rows,ago,3);
        long start = DAY_RANGE.lastNight().from;
        for (int i=0; i<=32; i++) {
            rows.add(point(start+i*15*MINUTE,90-i,i<12?Sample.LOCKED:Sample.OFF,i>=12 && i<24?1:0,i==0));
        }
        StandbyReport shortNight = new StandbyReport(DAY_RANGE,rows);
        assertEquals(Status.SHORT,shortNight.status);
        assertEquals(2*HOUR,shortNight.nights[0].total.offBattery);
        assertEquals(8,shortNight.nights[0].total.offDrop,.001);
        rows.clear();
        night(rows,0,32);
        rows.subList(8,16).clear();
        StandbyReport missing = new StandbyReport(DAY_RANGE,rows);
        assertEquals(Status.LOW_COVERAGE,missing.status);
        assertEquals(23,missing.nights[0].total.offDrop,.001);
        assertEquals(135*MINUTE,missing.nights[0].interruptedTime);
        assertFalse(StandbyReport.eligible(missing.nights[0]));
    }

    @Test public void noWarningBeforeSevenAndNoLeakFromLaterSamples() {
        List<Sample> rows = new ArrayList<>();
        for (int ago=3; ago>=0; ago--) night(rows,ago,ago==0 ? 32 : 4);
        StandbyReport early = new StandbyReport(new Range(null,DAY,START+5*HOUR,ZONE),rows);
        assertEquals(Status.ONGOING,early.status);
        assertEquals(6*HOUR,early.nights[0].total.offBattery);
        assertEquals(24,early.nights[0].total.offDrop,.001);
        assertEquals(Status.ELEVATED,new StandbyReport(new Range(null,DAY,START+7*HOUR,ZONE),rows).status);
    }

    @Test public void absentNightAndFullyChargedNightAreNotZeroDrainSamples() {
        StandbyReport empty = standby();
        assertFalse(empty.hasHistory());
        assertEquals(Status.NO_DATA,empty.status);
        List<Sample> rows = new ArrayList<>();
        for (int ago=3; ago>0; ago--) night(rows,ago,4);
        StandbyReport missing = new StandbyReport(DAY_RANGE,rows);
        assertTrue(missing.hasHistory());
        assertEquals(Status.NO_DATA,missing.status);
        assertEquals(3,missing.validNights);
        long start = DAY_RANGE.lastNight().from;
        for (int i=0; i<=32; i++) rows.add(point(start+i*15*MINUTE,100,Sample.OFF,1,i==0));
        StandbyReport plugged = new StandbyReport(DAY_RANGE,rows);
        assertEquals(Status.SHORT,plugged.status);
        assertEquals(100,plugged.nights[0].coverage(),0);
        assertEquals(0,plugged.nights[0].total.offBattery);
        assertTrue(Double.isNaN(plugged.nights[0].total.offRate()));
    }

    @Test public void nightRequiresBothEightyPercentCoverageAndThreeHoursOffBattery() {
        long start = DAY_RANGE.lastNight().from;
        // 恰好 384 分钟有效，其中前 180 分钟未接电息屏。分别少一毫秒都不能过关。
        for (int miss=0; miss<=2; miss++) {
            List<Sample> rows = new ArrayList<>();
            for (int i=0; i<=32; i++) {
                long t = start + i*12*MINUTE;
                if (miss==1 && i==32) t--; // 缩短总覆盖时长。
                if (miss==2 && i==15) t--; // 提早亮屏，记录覆盖不变。
                rows.add(point(t,90,i<15?Sample.OFF:Sample.LOCKED,0,i==0));
            }
            StandbyReport r = new StandbyReport(DAY_RANGE,rows);
            assertEquals(miss==0 ? Status.LEARNING : miss==1 ? Status.LOW_COVERAGE : Status.SHORT,r.status);
            assertEquals(miss==0,StandbyReport.eligible(r.nights[0]));
            assertEquals(miss==1 ? "<80%" : "80.0%",Ui.coverage(r.nights[0],StandbyReport.MIN_COVERAGE));
        }
    }

    @Test public void localWallClockAndThirtyDayBoundAreRespected() {
        ZoneId ny = ZoneId.of("America/New_York");
        for (LocalDate dst : Arrays.asList(LocalDate.of(2026,3,8),LocalDate.of(2026,11,1))) {
            long now = dst.atTime(11,23).atZone(ny).toInstant().toEpochMilli();
            Range week = new Range(null,WEEK,now,ny), before = week.weekBeforeSelection();
            int delta = dst.getMonthValue()==3 ? -1 : 1;
            assertEquals((168+delta)*HOUR,week.to-before.to);
            assertEquals((8+delta)*HOUR,week.lastNight().to-week.lastNight().from);
            assertEquals(8*HOUR,week.night(1).to-week.night(1).from);
            assertEquals(dst.minusWeeks(1),before.last);
            assertEquals(before.first.plusDays(6),before.last);
        }
        assertNull(new Range(MONDAY.minusDays(29),WEEK,START+HOUR,ZONE).weekBeforeSelection());
        assertNull(new Range(MONDAY.minusWeeks(4),WEEK,START+HOUR,ZONE).weekBeforeSelection());
        assertNull(new Range(MONDAY,MONTH,START+HOUR,ZONE).weekBeforeSelection());
        Range previous = new Range(MONDAY.minusWeeks(1),WEEK,START+HOUR,ZONE).weekBeforeSelection();
        assertEquals(START-7*Analysis.DAY,previous.to);
        assertEquals(7*Analysis.DAY,previous.to-previous.from);
    }

    @Test public void noFutureDataAtMondayMidnightOrAcrossNewYear() {
        Range first = new Range(null,WEEK,START,ZONE);
        List<Sample> rows = new ArrayList<>();
        addDay(rows,-7,4,1);
        addDay(rows,0,4,2);
        WeeklyReport empty = new WeeklyReport(UsageReport.summary(first,rows),rows);
        assertEquals(first.from,first.to);
        assertEquals(0,empty.previousDays);
        assertEquals(0,empty.sampledDays);
        assertFalse(empty.comparable);
        Range jan = new Range(null,WEEK,START+11*Analysis.DAY+9*HOUR,ZONE);
        assertEquals(LocalDate.of(2026,12,28),jan.first);
        assertEquals(LocalDate.of(2027,1,1),jan.last);
        assertEquals(START+4*Analysis.DAY+9*HOUR,jan.weekBeforeSelection().to);
        assertEquals(8*HOUR,jan.lastNight().to-jan.lastNight().from);
    }

    // 每天完整记录 23 小时。亮屏时长可变，其余时间为未接电息屏。
    private void addDay(List<Sample> rows, int day, int litQuarters, int loss) {
        long start = START+day*Analysis.DAY;
        for (int i=0; i<=92; i++) {
            boolean lit = i<litQuarters;
            int level = 95 - Math.min(i,litQuarters)*loss;
            rows.add(point(start+i*15*MINUTE,level,lit?Sample.UNLOCKED:Sample.OFF,0,i==0));
        }
    }

    @Test public void partialWeekUsesOnlyMatchingDatesAndPriorCutoff() {
        List<Sample> rows = new ArrayList<>();
        for (int i=-7; i<=-3; i++) addDay(rows,i,4,2);
        addDay(rows,0,4,1);
        addDay(rows,1,4,1);
        addDay(rows,2,8,2);
        addDay(rows,3,0,0); // 周四当前无亮屏，不能拿上周四额外的亮屏参与结论。
        Range w = new Range(null,WEEK,START+3*Analysis.DAY+12*HOUR,ZONE);
        WeeklyReport r = new WeeklyReport(UsageReport.summary(w,rows),rows);
        assertEquals(4,r.sampledDays);
        assertEquals(4,r.previousDays);
        assertEquals(81*HOUR,r.previous.total.covered);
        assertEquals(4*HOUR,r.previous.total.discharging);
        assertEquals(3,r.lit.days);
        assertEquals(6,r.lit.current,.001);
        assertEquals(8,r.lit.previous,.001);
        assertEquals(-2,r.lit.change(),.001); // 按实际亮屏时长加权，6%/h 对 8%/h。
        assertEquals(0,r.off.change(),.001);
        assertEquals(24,r.current.total.drop,.001);
    }

    @Test public void bothWeeksCanHaveThreeLitDaysButOnlyTwoPairs() {
        List<Sample> rows = new ArrayList<>();
        for (int i=-7; i<=-4; i++) addDay(rows,i,i==-4?0:4,1);
        for (int i=0; i<4; i++) addDay(rows,i,i==0?0:4,2);
        Range w = new Range(null,WEEK,START+4*Analysis.DAY,ZONE);
        WeeklyReport r = new WeeklyReport(UsageReport.summary(w,rows),rows);
        assertTrue(r.comparable);
        assertEquals(2,r.lit.days);
        assertTrue(Double.isNaN(r.lit.change()));
        assertEquals(4,r.off.days);
        assertEquals(0,r.off.change(),0);
    }

    @Test public void pairedDaysAloneCannotOverrideInsufficientCoverage() {
        List<Sample> rows = new ArrayList<>();
        for (int i=-7; i<=-5; i++) addDay(rows,i,4,1);
        for (int i=0; i<6; i++) addDay(rows,i,4,2);
        Range w = new Range(null,WEEK,START+6*Analysis.DAY,ZONE);
        WeeklyReport r = new WeeklyReport(UsageReport.summary(w,rows),rows);
        assertEquals(3,r.lit.days);
        assertEquals(3,r.off.days);
        assertFalse(r.comparable);
        assertTrue(Double.isNaN(r.lit.change()));
        assertTrue(Double.isNaN(r.off.change()));
    }

    @Test public void weeklyCoverageThresholdUsesExactDurationNotRoundedPercent() {
        List<Sample> rows = new ArrayList<>();
        for (int i=-7; i<=-5; i++) addDay(rows,i,4,1);
        for (int i=0; i<3; i++) addDay(rows,i,4,2);
        // 两周各 69 小时，再补一小时。窗口恰好 100 小时，向后挪 1 毫秒就不达标。
        for (int day : new int[]{-4,3}) {
            long start = START+day*Analysis.DAY;
            for (int i=0; i<=4; i++) rows.add(point(start+i*15*MINUTE,90,Sample.OFF,0,i==0));
        }
        rows.sort(java.util.Comparator.comparingLong(s -> s.time));
        for (int extra=0; extra<=1; extra++) {
            Range w = new Range(null,WEEK,START+100*HOUR+extra,ZONE);
            WeeklyReport r = new WeeklyReport(UsageReport.summary(w,rows),rows);
            assertEquals(extra==0,r.comparable);
            assertEquals(extra==0,Double.isFinite(r.lit.change()));
            assertEquals(extra==0 ? "70.0%" : "<70%",Ui.coverage(r.current,WeeklyReport.MIN_COVERAGE));
        }
    }

    @Test public void noChangeClaimForSparseWeeksOrRecoveredOnlyDays() {
        Range w = new Range(null,WEEK,START+3*Analysis.DAY+12*HOUR,ZONE);
        List<Sample> rows = new ArrayList<>();
        for (int i=-7; i<=-4; i++) addDay(rows,i,4,1);
        addDay(rows,0,4,2);
        addDay(rows,1,4,2);
        long t = START+2*Analysis.DAY;
        rows.add(point(t,85,Sample.UNLOCKED,0,true));
        rows.add(point(t+HOUR,70,Sample.UNLOCKED,0,false));
        List<Span> recovered = Collections.singletonList(new Span(t,t+HOUR,"video",true));
        WeeklyReport r = new WeeklyReport(new UsageReport(w,rows,recovered),rows);
        assertEquals(3,r.current.days.size());
        assertEquals(2,r.sampledDays);
        assertEquals(HOUR,r.current.total.recovered);
        assertEquals(16,r.current.total.drop,.00001);
        assertFalse(r.comparable);
        assertTrue(Double.isNaN(r.lit.change()));
        assertTrue(Double.isNaN(r.off.change()));
    }
}
