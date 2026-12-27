package com.bjut.batterydiary;

/** 备份预览只需采样范围与数量，不读取本机应用包名，也不把本机整份日记加载到内存。 */
final class DiaryInventory {
    final long readings, spans, earliest, latest;

    DiaryInventory(long readings, long spans, long earliest, long latest) {
        this.readings = readings;
        this.spans = spans;
        this.earliest = earliest;
        this.latest = latest;
    }

    static DiaryInventory of(DiaryArchive archive) {
        // 原始顺序是写入顺序。系统时间可能回拨，不能直接拿列表首尾当作日期范围。
        long min = Long.MAX_VALUE, max = 0;
        for (Sample row : archive.rows) {
            min = Math.min(min, row.time);
            max = Math.max(max, row.time);
        }
        return new DiaryInventory(archive.rows.size(), archive.spans.size(), max == 0 ? 0 : min, max);
    }

    boolean matches(DiaryInventory other) {
        return readings == other.readings && spans == other.spans
                && earliest == other.earliest && latest == other.latest;
    }

    String summary() {
        String counts = readings + " 条采样、" + spans + " 段应用记录";
        if (readings == 0) return counts;
        String range = Ui.date(earliest, "yyyy-MM-dd HH:mm");
        if (latest != earliest) range += " 至 " + Ui.date(latest, "yyyy-MM-dd HH:mm");
        return counts + "\n" + range;
    }

    String replacement(DiaryInventory incoming, long savedAt) {
        String warning = "";
        if (latest > incoming.latest) warning += "本机有更新的采样，恢复后会丢失。\n";
        if (spans > 0 && incoming.spans == 0) warning += "恢复后，本机应用记录会清空。\n";
        return "本机现有\n" + summary() + "\n\n备份可恢复（近 30 天）\n" + incoming.summary()
                + "\n备份时间：" + Ui.date(savedAt, "yyyy-MM-dd HH:mm") + "\n\n" + warning
                + "将替换全部日记并清除采样诊断，不会合并。设置和系统授权保持不变。建议先备份当前日记。";
    }
}
