package com.bjut.batterydiary;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.zip.CRC32;
import static org.junit.Assert.*;

public class DiaryArchiveTest {
    private static final long NOW = 1798000000000L;
    private static Sample row(long time) {
        return new Sample(time, 87, 0, 314, 3930, -123456, Sample.NA, false, Sample.UNLOCKED);
    }
    private DiaryArchive example() {
        return new DiaryArchive(NOW, Arrays.asList(row(NOW-29*Analysis.DAY), row(NOW-60000), row(NOW)),
                Collections.singletonList(new UsageReport.Span(NOW-60000, NOW, "org.example.app")));
    }
    private byte[] bytes() throws IOException {
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        example().write(stream);
        return stream.toByteArray();
    }
    @Test public void roundTripAndRetentionDoNotJoinOldSessions() throws IOException {
        DiaryArchive a = DiaryArchive.read(new ByteArrayInputStream(bytes()), NOW + 2*Analysis.DAY);
        assertEquals(2, a.rows.size());
        assertTrue(a.rows.get(0).boundary);
        assertEquals(Sample.UNLOCKED, a.rows.get(1).screen);
        assertEquals(Sample.NA, a.rows.get(1).microampHours);
        assertEquals(-123456, a.rows.get(1).microamps);
        assertEquals("org.example.app", a.spans.get(0).pkg);
        assertEquals(NOW, a.spans.get(0).end);
        assertThrows(IOException.class, () -> DiaryArchive.read(new ByteArrayInputStream(bytes()), NOW+31*Analysis.DAY));
    }
    @Test public void rejectCorruptTruncatedAppendedOrOversizeFiles() throws IOException {
        byte[] data = bytes(), flipped = data.clone(), huge = data.clone();
        flipped[31] ^= 1;
        ByteBuffer.wrap(huge).putInt(12, Integer.MAX_VALUE);
        for (byte[] invalid : new byte[][]{flipped, huge, new byte[60],
                Arrays.copyOf(data, data.length-1), Arrays.copyOf(data, data.length+1)}) {
            assertThrows(IOException.class, () -> DiaryArchive.read(new ByteArrayInputStream(invalid), NOW));
        }
    }
    private byte[] checksum(byte[] data) {
        CRC32 crc = new CRC32();
        crc.update(data, 0, data.length - 4);
        ByteBuffer.wrap(data).putInt(data.length - 4, (int) crc.getValue());
        return data;
    }
    @Test public void recoveredFlagRoundTripsAndOldArchivesRemainReadable() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new DiaryArchive(NOW, example().rows, Collections.singletonList(
                new UsageReport.Span(NOW-60000, NOW, "org.example.app", true))).write(out);
        byte[] data = out.toByteArray();
        assertEquals(0x42444a32, ByteBuffer.wrap(data).getInt());
        assertTrue(DiaryArchive.read(new ByteArrayInputStream(data), NOW).spans.get(0).recovered);
        data[data.length-5] = 2;
        assertThrows(IOException.class, () -> DiaryArchive.read(new ByteArrayInputStream(checksum(data)), NOW));
        // A one-span BDJ1 file ends directly after the package name, then CRC.
        byte[] old = Arrays.copyOf(data, data.length-1);
        ByteBuffer.wrap(old).putInt(0, 0x42444a31);
        DiaryArchive original = DiaryArchive.read(new ByteArrayInputStream(checksum(old)), NOW);
        assertFalse(original.spans.get(0).recovered);
        assertEquals("org.example.app", original.spans.get(0).pkg);
    }
    @Test public void csvUsesUtcAndEmptyUnavailableFieldsWithoutAppNames() throws IOException {
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        example().csv(stream);
        String csv = stream.toString("UTF-8");
        assertEquals(4, csv.split("\r\n").length);
        assertTrue(csv.contains("Z,87,0,31.4,3930,-123456,,unlocked,0"));
        assertFalse(csv.contains("org.example.app"));
    }

    @Test public void checkedExportSeparatesUnknownMissingAndStandardWithoutChangingLegacy() throws Exception {
        DiaryArchive archive = new DiaryArchive(NOW,Arrays.asList(row(NOW-60000),
                new Sample(NOW,80,0,316,4200,-380,4000,true,Sample.OFF)),Collections.emptyList());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        archive.checkedCsv(out,0);
        String[] csv = out.toString("UTF-8").split("\r\n");
        assertTrue(csv[0].contains("current_raw,charge_raw"));
        assertTrue(csv[1].contains("uA,,STANDARD,MISSING,-123.456,,"));
        assertTrue(csv[2].endsWith("-380,4000,off,1,,,UNKNOWN,UNKNOWN,,,"));
        assertEquals(16,csv[2].split(",",-1).length);
        out.reset();
        archive.csv(out);
        assertEquals(9,out.toString("UTF-8").split("\r\n")[2].split(",").length);
    }
}
