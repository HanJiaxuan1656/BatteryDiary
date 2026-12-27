package com.bjut.batterydiary;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;
import static com.bjut.batterydiary.Analysis.*;
import static com.bjut.batterydiary.Sample.*;
import static com.bjut.batterydiary.UsageReport.*;
import static org.junit.Assert.*;

public class ForecastTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final long START = LocalDate.of(2026,12,27).atStartOfDay(ZONE).toInstant().toEpochMilli();
    private static final Range TODAY = new Range(null, UsageReport.DAY, START + 12*HOUR, ZONE);

    private Sample p(int minute, int level, int screen) {
        return new Sample(START + minute*MINUTE, level, 0, 325, 3900, NA, NA, false, screen);
    }

    private RuntimeForecast forecast(List<Sample> rows) { return new RuntimeForecast(new Session(rows, true)); }

    @Test public void afterStandbyUnlockedAndIdleEstimatesUseDifferentEvidence() {
        List<Sample> rows = new ArrayList<>();
        for (int i=0; i<8; i++) rows.add(p(i*15, 90-i/4, OFF));
        rows.add(p(120,88,UNLOCKED));
        rows.add(p(125,87,UNLOCKED));
        rows.add(p(130,86,UNLOCKED));
        RuntimeForecast r = forecast(rows);
        assertSame(r.lit, r.primary(p(130,86,UNLOCKED)));
        assertSame(r.off, r.primary(p(130,86,OFF)));
        assertSame(r.mixed, r.primary(p(130,86,LOCKED)));
        assertEquals(430*MINUTE, r.lit.remaining(86));
        assertEquals(86*HOUR, r.off.remaining(86));
        assertEquals(12, r.lit.rate(), .0001);
        assertEquals(1, r.off.rate(), .0001);
        assertEquals(55*MINUTE, r.mixed.duration);
        assertEquals(3, r.mixed.drop);
        assertFalse(r.lit.substantial());
    }

    @Test public void forecastPrefersLastHourThenExtendsOnlyAsFarAsThreeHours() {
        List<Sample> rows = new ArrayList<>();
        for (int i=0; i<=16; i++) rows.add(p(15*i, 95-i-(i>12 ? i-12 : 0), UNLOCKED));
        RuntimeForecast r = forecast(rows);
        assertEquals(HOUR, r.lit.duration);
        assertEquals(8, r.lit.drop);
        assertTrue(r.lit.substantial());
        for (int i=13; i<=16; i++) rows.set(i,p(15*i,83,UNLOCKED));
        r = forecast(rows);
        assertEquals(3*HOUR, r.lit.duration);
        assertEquals(8, r.lit.drop);
        assertNull(new RuntimeForecast(null).primary(rows.get(16)));
    }

    @Test public void noPredictionsWithOldOrMismatchedLiveValues() {
        RuntimeForecast r = forecast(Arrays.asList(p(0,52,UNLOCKED),p(10,50,OFF)));
        assertSame(r.mixed,r.primary(p(12,50,OFF)));
        assertNull(r.primary(p(13,50,OFF)));
        assertNull(r.primary(p(9,50,OFF)));
        assertNull(r.primary(p(10,49,UNLOCKED)));
        assertNull(r.primary(new Sample(START+10*MINUTE,50,1,0,0,0,0,false,UNLOCKED)));
        assertNull(forecast(Arrays.asList(p(0,2,UNLOCKED),p(10,0,UNLOCKED))).primary(p(10,0,UNLOCKED)));
    }

    @Test public void forecastDoesNotReachAcrossInterruptionsOrMeterRebounds() {
        for (Sample split : Arrays.asList(p(10,59,UNLOCKED), p(35,57,UNLOCKED), p(15,61,UNLOCKED),
                new Sample(START+15*MINUTE,59,0,0,0,0,0,true,UNLOCKED),
                new Sample(START+15*MINUTE,59,1,0,0,0,0,false,UNLOCKED))) {
            int minute = (int)((split.time-START)/MINUTE);
            Sample last = p(minute+5,split.level-1,UNLOCKED);
            RuntimeForecast r = forecast(Arrays.asList(p(0,65,UNLOCKED),p(10,60,UNLOCKED),split,last));
            assertNull(r.primary(last));
            assertTrue(r.mixed.duration <= 5*MINUTE);
        }
    }

    @Test public void mixedFallbackExcludesLockedTimeFromBothSpecificScenarios() {
        RuntimeForecast r = forecast(Arrays.asList(p(0,76,UNLOCKED),p(5,75,LOCKED),p(15,73,OFF),p(30,72,UNLOCKED)));
        assertEquals(5*MINUTE,r.lit.duration);
        assertEquals(15*MINUTE,r.off.duration);
        assertEquals(-1,r.off.remaining(72));
        assertSame(r.mixed,r.primary(p(30,72,UNLOCKED)));
        assertEquals(4,r.mixed.drop);
        assertEquals(30*MINUTE,r.mixed.duration);
    }

    @Test public void wakingUpCannotBypassStandbyMinimumViaMixedEstimate() {
        List<Sample> rows = new ArrayList<>(Arrays.asList(p(0,77,OFF),p(15,76,OFF),p(30,75,OFF)));
        RuntimeForecast r = forecast(rows);
        assertTrue(r.mixed.mostlyIdle());
        assertNull(r.primary(p(30,75,UNLOCKED)));
        rows.add(p(45,75,OFF));
        rows.add(p(60,75,UNLOCKED));
        r = forecast(rows);
        assertEquals(HOUR,r.mixed.idle);
        assertSame(r.mixed,r.primary(p(60,75,UNLOCKED)));
    }

    private List<DrainPeak> peaks(List<Sample> rows, double lit, double off) {
        return DrainPeak.find(UsageReport.summary(TODAY, rows), rows, lit, off);
    }

    @Test public void peakUsesActualEndpointsAndOnlyTheMeasuredPartsOfMergedApps() {
        List<Sample> rows = Arrays.asList(p(-5,96,UNLOCKED),p(0,90,UNLOCKED),p(5,89,UNLOCKED),
                p(10,88,UNLOCKED),p(15,86,UNLOCKED),p(20,84,UNLOCKED),p(25,83,OFF));
        List<Span> apps = Arrays.asList(new Span(START,START+8*MINUTE,"reader"),
                new Span(START+8*MINUTE,START+10*MINUTE,"other"),
                new Span(START+10*MINUTE,START+24*MINUTE,"reader"));
        UsageReport report = new UsageReport(TODAY,rows,apps);
        DailyReport daily = new DailyReport(report, rows);
        assertEquals(1,daily.peaks.size());
        DrainPeak peak = daily.peaks.get(0);
        assertEquals(START+5*MINUTE,peak.start.time);
        assertEquals(START+20*MINUTE,peak.end.time);
        assertEquals(5,peak.drop());
        assertEquals(20,peak.rate,.0001);
        assertEquals("reader",peak.foreground.pkg);
        assertEquals(13*MINUTE,peak.foregroundTime);
        assertEquals(7,report.total.drop,.0001);
        assertEquals(22*MINUTE,daily.leadingApp.used);
    }

    @Test public void litAndStandbyRequireTheirOwnAbsoluteAndPersonalThresholds() {
        List<Sample> rows = Arrays.asList(p(0,90,UNLOCKED),p(5,89,UNLOCKED),p(15,86,OFF),
                p(30,85,OFF),p(45,84,OFF));
        assertEquals(2,peaks(rows,Double.NaN,Double.NaN).size());
        assertEquals(0,peaks(rows,11,3).size());
        DrainPeak dark = peaks(rows,11,4/1.5).get(0);
        assertFalse(dark.lit());
        assertEquals(4,dark.threshold,.0001);
        assertNull(dark.foreground);
        assertTrue(peaks(rows,16/1.5,3).get(0).lit());
        assertTrue(peaks(Arrays.asList(p(0,90,UNLOCKED),p(5,89,UNLOCKED),p(15,87,OFF)),1,1).isEmpty());
    }

    @Test public void gapsPowerRestartsCorrectionsAndClockRollbackCannotTriggerAPeak() {
        for (Sample middle : Arrays.asList(p(10,85,LOCKED),p(10,85,UNKNOWN),p(10,85,OFF),p(10,92,UNLOCKED),
                p(10,90,UNLOCKED),p(10,82,UNLOCKED),p(3,85,UNLOCKED),p(18,85,UNLOCKED),
                new Sample(START+10*MINUTE,85,0,0,0,0,0,true,UNLOCKED),
                new Sample(START+10*MINUTE,85,1,0,0,0,0,false,UNLOCKED))) {
            assertTrue(peaks(Arrays.asList(p(0,90,UNLOCKED),middle,p(20,82,UNLOCKED)),0,0).isEmpty());
        }
        assertTrue(peaks(Arrays.asList(p(30,95,OFF),p(0,90,UNLOCKED),p(10,86,UNLOCKED),p(20,81,UNLOCKED)),0,0).isEmpty());
        assertTrue(peaks(Arrays.asList(p(-1,95,UNLOCKED),p(6,90,UNLOCKED),p(14,87,UNLOCKED)),0,0).isEmpty());
        assertTrue(peaks(Arrays.asList(p(706,95,UNLOCKED),p(713,90,UNLOCKED),p(721,87,UNLOCKED)),0,0).isEmpty());
    }

    @Test public void overlappingWindowsCollapseAndOnlyThreeLargestRatiosRemain() {
        List<Sample> rows = new ArrayList<>();
        for (int n=0;n<5;n++) {
            for (int m=0;m<=30;m+=5) rows.add(p(n*60+m,95-m/5*(n+2),UNLOCKED));
        }
        List<DrainPeak> found = peaks(rows,0,0);
        assertEquals(3,found.size());
        for (int i=0;i<3;i++) assertEquals(START+(4-i)*HOUR,found.get(i).start.time);
    }

    @Test public void sparseButContinuousRecordsNeedTwoRealDropsWithinTheExtendedWindow() {
        List<Sample> sparse = Arrays.asList(p(0,90,UNLOCKED),p(15,86,UNLOCKED),p(30,82,UNLOCKED));
        assertEquals(16,peaks(sparse,0,0).get(0).rate,.00001);
        List<Sample> apart = Arrays.asList(p(0,90,UNLOCKED),p(15,85,UNLOCKED),p(30,85,UNLOCKED),p(31,80,UNLOCKED));
        assertTrue(peaks(apart,0,0).isEmpty());
    }

    @Test public void midnightAndLateBedtimesBelongToTheEndDate() {
        for (int[] invalid : new int[][]{{0,0},{-1,300},{5,1440},{120,299},{120,841},{1380,119}}) {
            assertNull(NightWindow.ofMinutes(invalid[0],invalid[1]));
        }
        assertNotNull(NightWindow.ofMinutes(120,300));
        assertNotNull(NightWindow.ofMinutes(720,0));
        NightWindow late = NightWindow.ofMinutes(135,495);
        Range day = new Range(null,UsageReport.DAY,START + 9*HOUR,ZONE,late);
        assertEquals(START+135*MINUTE,day.lastNight().from);
        assertEquals(START+495*MINUTE,day.lastNight().to);
        assertEquals(START+135*MINUTE-7*Analysis.DAY,day.night(7).from);
        Range midnight = new Range(null,UsageReport.DAY,START + HOUR,ZONE,NightWindow.ofMinutes(1200,0));
        assertEquals(START-4*HOUR,midnight.lastNight().from);
        assertEquals(START,midnight.lastNight().to);
    }

    @Test public void scheduleAppliesToAllComparisonNightsAndDoesNotUseFutureTime() {
        NightWindow late = NightWindow.ofMinutes(120,480);
        List<Sample> rows = new ArrayList<>();
        for (int d=-7;d<=0;d++) {
            for (int i=0;i<=32;i++) rows.add(p(d*1440+i*15,95-(i<=8?i*2:16+(i-8)/(d==0?4:8)),OFF));
        }
        Range early = new Range(null,UsageReport.DAY,START+HOUR,ZONE,late);
        StandbyReport report = new StandbyReport(early,rows);
        assertEquals(StandbyReport.Status.NOT_STARTED,report.status);
        assertTrue(report.hasHistory());
        assertEquals(early.to,early.lastNight().from);
        assertEquals(0,report.nights[0].recordingTime());
        report = new StandbyReport(new Range(null,UsageReport.DAY,START+7*HOUR,ZONE,late),rows);
        assertEquals(StandbyReport.Status.ONGOING,report.status);
        assertEquals(5*HOUR,report.nights[0].total.offBattery);
        report = new StandbyReport(new Range(null,UsageReport.DAY,START+8*HOUR,ZONE,late),rows);
        assertEquals(StandbyReport.Status.ELEVATED,report.status);
        assertEquals(7,report.validNights);
        assertEquals(.5,report.baseline,.0001);
        assertEquals(6,report.nights[0].total.offDrop,.0001);
    }

    @Test public void customScheduleUsesLocalClockAcrossDstAndNewYear() {
        ZoneId ny = ZoneId.of("America/New_York");
        NightWindow w = NightWindow.ofMinutes(30,390);
        for (int[] day : new int[][]{{3,8,5},{11,1,7}}) {
            long noon = LocalDate.of(2026,day[0],day[1]).atTime(12,0).atZone(ny).toInstant().toEpochMilli();
            Range range = new Range(null,UsageReport.DAY,noon,ny,w);
            assertEquals(day[2]*HOUR,range.lastNight().to-range.lastNight().from);
            assertEquals(6*HOUR,range.night(1).to-range.night(1).from);
        }
        Range jan = new Range(null,UsageReport.DAY,START+5*Analysis.DAY+9*HOUR,ZONE,NightWindow.ofMinutes(1350,390));
        assertEquals(LocalDate.of(2026,12,31),jan.lastNight().first);
        assertEquals(8*HOUR,jan.lastNight().to-jan.lastNight().from);
    }
}
