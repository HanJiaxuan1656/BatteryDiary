package com.bjut.batterydiary;

import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static com.bjut.batterydiary.Analysis.*;
import static org.junit.Assert.*;

public class AnalysisTest {
    private Sample point(int minute, int level, int plug, int counter) {
        return new Sample(minute * MINUTE, level, plug, 325, 4100, -1000000, counter, false);
    }
    private Session charge(int start, int end, int minutes, int delta) {
        return new Session(Arrays.asList(point(0, start, 1, 1000000),
                point(minutes, end, 1, 1000000 + delta)), false);
    }
    @Test public void sensorUnitsAndMissingValues() {
        Sample s = point(0, 66, 0, 2000000);
        assertEquals(4.1, s.watts(), .00001);
        assertEquals(32.5, s.celsius(), .00001);
        Sample missing = new Sample(0, 1, 0, Sample.NA, 4000, Sample.NA, Sample.NA, true);
        assertTrue(Double.isNaN(missing.watts()));
        assertTrue(Double.isNaN(missing.celsius()));
    }
    @Test public void backgroundHintsPreferBrandThenManufacturerAndFinallyAndroidDefaults() {
        assertTrue(BackgroundGuide.searchTip("HONOR", "unknown").contains("应用启动管理"));
        assertTrue(BackgroundGuide.searchTip("unknown", "HUAWEI").contains("手动管理"));
        assertTrue(BackgroundGuide.searchTip(" POCO ", "Xiaomi").contains("无限制"));
        assertTrue(BackgroundGuide.searchTip("OnePlus", "OPPO").contains("应用耗电管理"));
        assertTrue(BackgroundGuide.searchTip("realme", "unknown").contains("自启动管理"));
        assertTrue(BackgroundGuide.searchTip("iQOO", "vivo").contains("后台高耗电"));
        assertTrue(BackgroundGuide.searchTip("samsung", "unknown").contains("深度休眠"));
        assertTrue(BackgroundGuide.searchTip("google", "google").contains("应用信息 → 电池"));
    }
    @Test public void samplesDeduplicateButKeepTransitions() {
        Sample last = point(10, 40, 1, 2000000);
        assertTrue(shouldRecord(null, last));
        assertFalse(shouldRecord(last, last));
        assertTrue(shouldRecord(last, point(10, 41, 1, 2050000)));
        assertTrue(shouldRecord(last, point(10, 40, 0, 2000000)));
        assertTrue(shouldRecord(last, point(11, 40, 1, 2000000)));
    }
    @Test public void diagnosticsUseMonotonicClocksAndKeepAutomaticReadingAcrossCheckpoints() {
        SamplingStats stats = new SamplingStats();
        stats.saved(stats.record(DAY, 2*MINUTE, MINUTE, "定时采样", false), false, DAY);
        stats.saved(stats.record(DAY + HOUR, 3*MINUTE, 2*MINUTE, "界面切换", true), false, DAY + HOUR); // Wall clock jumped.
        assertFalse(stats.summary().contains("最近一次间隔"));
        stats.saved(stats.record(DAY + HOUR + 17*MINUTE, 20*MINUTE, 7*MINUTE, "界面切换", true), false, DAY + HOUR + 17*MINUTE);
        assertTrue(stats.summary().contains("定时采样"));
        assertTrue(stats.summary().contains("间隔 17 分钟，其中系统深度休眠约 12 分钟"));
        stats.saved(stats.record(DAY + HOUR + 21*MINUTE, 24*MINUTE, 11*MINUTE, "系统分钟广播", false), false, DAY + HOUR + 21*MINUTE);
        assertTrue(stats.summary().contains("间隔 4 分钟，其中系统深度休眠约 0 分钟"));
    }
    @Test public void freshnessDependsOnSavedAutomaticReadingsNotUiOrQueueCompletionTime() {
        SamplingStats stats = new SamplingStats();
        SamplingStats.Reading first = stats.record(DAY, MINUTE, MINUTE, "定时采样", false);
        assertTrue(stats.status(MINUTE).contains("等待"));
        stats.saved(first, false, DAY + 2*MINUTE);
        assertTrue(stats.status(3*MINUTE).contains("记录正常"));
        assertTrue(stats.status(4*MINUTE).contains("采样延迟"));
        assertTrue(stats.status(16*MINUTE).contains("采样延迟"));
        stats.saved(stats.record(DAY + HOUR, 17*MINUTE, MINUTE, "界面切换", true), false, DAY + HOUR);
        assertTrue(stats.status(17*MINUTE).contains("采样中断"));
        assertTrue(stats.due(17*MINUTE));
        SamplingStats.Reading retry = stats.record(DAY + HOUR + 1, 18*MINUTE, 2*MINUTE, "定时采样", false);
        assertTrue(stats.status(18*MINUTE).contains("中断"));
        stats.failed(DAY + HOUR + 2);
        assertTrue(stats.status(18*MINUTE).contains("写入失败"));
        stats.saved(retry, false, DAY + HOUR + 5*MINUTE);
        assertTrue(stats.status(23*MINUTE).contains("采样延迟"));
    }
    @Test public void diagnosticsDeduplicateRepeatedFailuresAndRoutineSaves() {
        SamplingStats stats = new SamplingStats();
        assertTrue(stats.invalidReading());
        assertFalse(stats.invalidReading());
        assertTrue(stats.status(0).contains("无法读取"));
        for (int i=0; i<=62; ++i) {
            long t = i * MINUTE;
            SamplingStats.Reading r = stats.record(DAY+t, t, t, "定时采样", false);
            String event = stats.saved(r, i>=62, DAY+t);
            if (i == 0 || i == 60 || i == 62) assertNotNull(event);
            else assertNull(event);
        }
        assertTrue(stats.failed(2*DAY));
        assertFalse(stats.failed(2*DAY));
        assertTrue(stats.invalidReading());
    }
    @Test public void restartSleepClockReversalAndUnplugBreakHistory() {
        List<Sample> input = Arrays.asList(point(0, 15, 1, 0), point(1, 16, 2, 0),
                point(2, 16, 0, 0), point(18, 15, 0, 0),
                new Sample(19*MINUTE, 15, 0, 0, 0, 0, 0, true), point(17, 15, 0, 0));
        List<Session> list = sessions(input, true, 18 * MINUTE);
        assertEquals(5, list.size());
        assertTrue(list.get(0).running);
        assertFalse(list.get(1).running);
        assertEquals(2, list.get(4).samples.size());
        assertFalse(sessions(input, true, 50 * MINUTE).get(0).running);
        assertTrue(sessions(Collections.emptyList(), false, 0).isEmpty());
    }
    @Test public void validCapacityUsesChargeDeltaAndPercentagePoints() {
        assertEquals(5000, charge(10, 30, 10, 1000000).fullCapacity(), .01);
        assertEquals(4300, charge(40, 70, 12, 1290000).fullCapacity(), .01);
    }
    @Test public void rejectShortOutlierMissingAndActiveSessions() {
        for (Session s : Arrays.asList(charge(20, 39, 10, 900000), charge(20, 50, 4, 1500000),
                charge(20, 50, 10, -50000), charge(10, 40, 10, 14000000),
                new Session(charge(10, 40, 10, 1200000).samples, true),
                new Session(Arrays.asList(point(0, 10, 1, Sample.NA), point(10, 40, 1, 2000000)), false))) {
            assertTrue(Double.isNaN(s.fullCapacity()));
        }
    }
    @Test public void capacityWaitsForThreeThenUsesMedianAndDesign() {
        List<Session> data = new ArrayList<>();
        data.add(charge(10, 30, 10, 980000));
        data.add(charge(10, 30, 10, 950000));
        assertTrue(Double.isNaN(new Capacity(data).mah));
        data.add(charge(10, 30, 10, 1500000));
        Capacity c = new Capacity(data);
        assertEquals(4900, c.mah, .01);
        assertTrue(Double.isNaN(c.percent(0)));
        assertEquals(98, c.percent(5000), .01);
        data.add(charge(10, 30, 10, 960000));
        assertEquals(4850, new Capacity(data).mah, .01);
    }
    @Test public void capacityLimitsWindowToTenMostRecentValidCharges() {
        List<Session> data = new ArrayList<>();
        for (int i = 0; i < 18; i++) data.add(charge(10, 30, 12, 800000 + i*10000));
        Capacity c = new Capacity(data);
        assertEquals(10, c.count);
        assertEquals(4225, c.mah, .01);
        assertEquals(16, c.estimates.size());
        assertEquals(4800, c.estimates.get(0).value(0), .01);
        assertEquals(95.5, c.estimates.get(1).value(5000), .01);
        assertEquals(c.mah, c.estimates.get(15).mah, 0);
    }
    @Test public void historyOmitsPartialAndInvalidChargesAndUsesCompletionTime() {
        List<Session> data = Arrays.asList(new Session(charge(10, 30, 20, 950000).samples, true),
                charge(10, 30, 17, 940000), charge(10, 20, 16, 470000), charge(10, 30, 15, 980000),
                charge(10, 30, 12, 960000), charge(10, 30, 10, 920000));
        Capacity c = new Capacity(data);
        assertEquals(2, c.estimates.size());
        assertEquals(15*MINUTE, c.estimates.get(0).time);
        assertEquals(4800, c.estimates.get(0).mah, 0);
        assertEquals(17*MINUTE, c.estimates.get(1).time);
        assertEquals(4750, c.mah, 0);
    }
    @Test public void predictsOnlyWithMeaningfulRecentDischarge() {
        Sample a = point(0, 90, 0, 0), b = point(12, 87, 0, 0);
        Session s = new Session(Arrays.asList(a, b), true);
        assertEquals(15, s.dischargeRate(), 0);
        assertEquals(348*MINUTE, remainingTime(s, b));
        assertEquals(-1, remainingTime(new Session(s.samples, false), b));
        assertEquals(-1, remainingTime(s, point(13, 87, 1, 0)));
        assertEquals(-1, remainingTime(new Session(Arrays.asList(a, point(15,89,0,0)), true), b));
        assertEquals(-1, remainingTime(new Session(Arrays.asList(a, point(9,87,0,0)), true), b));
    }
    @Test public void chargingAlertDoesNotRepeatUntilUnplugged() {
        Alert alert = new Alert();
        assertFalse(alert.update(point(0, 79, 1, 0), true, 80));
        assertFalse(alert.update(point(1, 81, 1, 0), false, 80));
        assertTrue(alert.update(point(2, 81, 1, 0), true, 80));
        assertFalse(alert.update(point(3, 79, 1, 0), true, 80));
        assertFalse(alert.update(point(4, 80, 1, 0), true, 80));
        assertFalse(alert.update(point(5, 80, 0, 0), true, 80));
        assertTrue(alert.update(point(6, 80, 1, 0), true, 80));
    }
    @Test public void customThresholdHonorsCrossingsAndKeepsTheLatchWhenEdited() {
        Alert alert = new Alert();
        assertFalse(alert.update(point(0, 81, 1, 0), true, 90));
        assertTrue(alert.update(point(1, 91, 1, 0), true, 90));
        assertFalse(alert.update(point(2, 92, 1, 0), true, 85));
        assertFalse(alert.update(point(3, 95, 0, 0), true, 85));
        assertTrue(alert.update(point(4, 100, 1, 0), true, 100));
    }
}
