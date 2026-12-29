package com.bjut.batterydiary;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedWriter;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.CheckedOutputStream;

/** Portable data only. No SQLite files, serialized objects, settings or access grants. */
final class DiaryArchive {
    private static final int BDJ1 = 0x42444a31, BDJ2 = 0x42444a32;
    static final int MAX_READINGS = 150_000, MAX_SPANS = 100_000;
    private static final int MAX_PACKAGE_BYTES = 8 * 1024 * 1024;
    final long savedAt;
    final List<Sample> rows;
    final List<UsageReport.Span> spans;

    DiaryArchive(long savedAt, List<Sample> rows, List<UsageReport.Span> spans) {
        this.savedAt = savedAt;
        this.rows = rows;
        this.spans = spans;
    }

    private static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException("Invalid or unsupported diary");
    }
    private static boolean sensor(int n, int min, int max) {
        return n == Sample.NA || (n >= min && n <= max);
    }
    private static void validate(Sample s, long savedAt) throws IOException {
        require(s.time > 0 && s.time <= savedAt && s.level >= 0 && s.level <= 100 && s.source >= 0
                && sensor(s.temperature, -500, 1200) && sensor(s.millivolts, 1, 20000)
                && sensor(s.microamps, -30_000_000, 30_000_000) && sensor(s.microampHours, 1, 30_000_000)
                && s.screen >= Sample.UNKNOWN && s.screen <= Sample.LOCKED);
    }
    private static void validate(UsageReport.Span s, long savedAt) throws IOException {
        require(s.start > 0 && s.start < s.end && s.end <= savedAt && !s.pkg.isEmpty() && s.pkg.length() <= 255);
        for (int i=0; i<s.pkg.length(); i++) {
            char ch = s.pkg.charAt(i);
            require(ch >= 33 && ch <= 126);
        }
    }
    void write(OutputStream stream) throws IOException {
        require(!rows.isEmpty() && rows.size() <= MAX_READINGS && spans.size() <= MAX_SPANS);
        CRC32 crc = new CRC32();
        DataOutputStream out = new DataOutputStream(new CheckedOutputStream(new BufferedOutputStream(stream), crc));
        out.writeInt(BDJ2);
        out.writeLong(savedAt);
        out.writeInt(rows.size());
        out.writeInt(spans.size());
        for (Sample s : rows) {
            validate(s, savedAt);
            out.writeLong(s.time);
            out.writeInt(s.level);
            out.writeInt(s.source);
            out.writeInt(s.temperature);
            out.writeInt(s.millivolts);
            out.writeInt(s.microamps);
            out.writeInt(s.microampHours);
            out.writeBoolean(s.boundary);
            out.writeByte(s.screen);
        }
        int bytes = 0;
        for (UsageReport.Span s : spans) {
            validate(s, savedAt);
            bytes += s.pkg.length();
            require(bytes <= MAX_PACKAGE_BYTES);
            out.writeLong(s.start);
            out.writeLong(s.end);
            out.writeByte(s.pkg.length());
            out.write(s.pkg.getBytes(StandardCharsets.US_ASCII));
            out.writeBoolean(s.recovered);
        }
        out.writeInt((int)crc.getValue());
        out.flush();
    }

    // Validate the entire file before presenting a replacement confirmation. No second URI read.
    static DiaryArchive read(InputStream stream, long now) throws IOException {
        CRC32 crc = new CRC32();
        DataInputStream in = new DataInputStream(new CheckedInputStream(new BufferedInputStream(stream), crc));
        int format = in.readInt();
        require(format == BDJ1 || format == BDJ2);
        long saved = in.readLong(), cutoff = now - 30 * Analysis.DAY;
        int count = in.readInt(), spanCount = in.readInt();
        require(saved > 0 && saved <= now && count > 0 && count <= MAX_READINGS
                && spanCount >= 0 && spanCount <= MAX_SPANS);
        List<Sample> rows = new ArrayList<>();
        List<UsageReport.Span> spans = new ArrayList<>();
        boolean split = false;
        for (int i=0; i<count; i++) {
            long time = in.readLong();
            int level = in.readInt(), source = in.readInt(), temp = in.readInt(), mv = in.readInt();
            int ua = in.readInt(), uah = in.readInt(), boundary = in.readUnsignedByte();
            require(boundary <= 1);
            Sample s = new Sample(time, level, source, temp, mv, ua, uah, split || boundary == 1, in.readByte());
            validate(s, saved);
            split = time < cutoff;
            if (!split) rows.add(s);
        }
        int bytes = 0;
        for (int i=0; i<spanCount; i++) {
            long start = in.readLong(), end = in.readLong();
            byte[] name = new byte[in.readUnsignedByte()];
            bytes += name.length;
            require(bytes <= MAX_PACKAGE_BYTES);
            in.readFully(name);
            String pkg = new String(name, StandardCharsets.US_ASCII);
            int recovered = format == BDJ2 ? in.readUnsignedByte() : 0;
            require(recovered <= 1);
            UsageReport.Span span = new UsageReport.Span(start, end, pkg, recovered == 1);
            validate(span, saved);
            if (end > cutoff) spans.add(new UsageReport.Span(Math.max(start, cutoff), end, pkg, span.recovered));
        }
        int checksum = (int)crc.getValue();
        require(in.readInt() == checksum && in.read() == -1 && !rows.isEmpty());
        return new DiaryArchive(saved, rows, spans);
    }

    private static String field(int value) { return value == Sample.NA ? "" : Integer.toString(value); }
    private static String numeric(double value) {
        return Double.isFinite(value) ? java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString() : "";
    }

    private static String unit(SensorUnits.Status status, String base) {
        return status == SensorUnits.Status.INFERRED ? "m" + base :
                status == SensorUnits.Status.STANDARD ? "u" + base : "";
    }

    void csv(OutputStream stream) throws IOException {
        exportCsv(stream, null);
    }

    void checkedCsv(OutputStream stream, int design) throws IOException {
        exportCsv(stream, design);
    }

    private void exportCsv(OutputStream stream, Integer design) throws IOException {
        BufferedWriter out = new BufferedWriter(new OutputStreamWriter(stream, StandardCharsets.UTF_8));
        out.write("\ufefftime_utc,level_pct,source_code,temperature_c,voltage_mv,");
        out.write(design == null ? "current_ua,charge_uah,screen,boundary\r\n"
                : "current_raw,charge_raw,screen,boundary,current_unit,charge_unit,current_unit_status,"
                        + "charge_unit_status,current_ma,charge_mah,power_w\r\n");
        String[] screens = {"unknown", "off", "unlocked", "locked"};
        for (Sample s : design == null ? rows : SensorUnits.resolve(rows, design)) {
            String temp = s.temperature == Sample.NA ? "" : Double.toString(s.celsius());
            out.write(Instant.ofEpochMilli(s.time) + "," + s.level + "," + s.source + "," + temp + ","
                    + field(s.millivolts) + "," + field(s.microamps) + "," + field(s.microampHours) + ","
                    + screens[s.screen+1] + "," + (s.boundary ? 1 : 0));
            if (design != null) {
                SensorUnits.Status current = s.units.current(s), charge = s.units.charge(s);
                out.write("," + unit(current, "A") + "," + unit(charge, "Ah") + "," + current + "," + charge
                        + "," + numeric(s.currentMa()) + "," + numeric(s.chargeMah()) + "," + numeric(s.watts()));
            }
            out.write("\r\n");
        }
        out.flush();
    }
}
