package com.bjut.batterydiary;

import java.util.List;

/** 主趋势图的时间轴与指标无关。只在用户改变窗口时截取读数，不在拖动选点时查询数据库。 */
final class TrendWindow {
    static final long MIN_SPAN = 15 * Analysis.MINUTE;
    final long start, end, from, to;

    TrendWindow(List<Sample> rows, long since, long now, long savedFrom, long savedTo) {
        long first = now, last = since;
        for (Sample s : rows) {
            first = Math.min(first, s.time);
            last = Math.max(last, s.time);
        }
        // 新安装时让少量记录铺满横轴；不能按单项传感器的可用范围裁剪，否则换指标会跳时间。
        long margin = Math.max(Analysis.MINUTE, (last - first) / 20);
        start = first < last ? Math.max(since, first - margin) : since;
        end = Math.max(start + 1, first < last ? Math.min(now, last + margin) : now);
        // 新采样、旋转或跨过滚动时间范围后，尽量保留正在查看的绝对时间。过期则回到全图。
        if (savedFrom < savedTo && savedTo >= start && savedFrom <= end) {
            long width = Math.min(end - start, Math.max(MIN_SPAN, savedTo - savedFrom));
            from = Math.max(start, Math.min(savedFrom, end - width));
            to = from + width;
        } else {
            from = start;
            to = end;
        }
    }

    private TrendWindow(TrendWindow source, long left, long width) {
        start = source.start;
        end = source.end;
        from = Math.max(start, Math.min(left, end - width));
        to = from + width;
    }

    boolean full() { return from == start && to == end; }
    TrendWindow reset() { return new TrendWindow(this, start, end - start); }
    TrendWindow zoom(boolean in, long focus) {
        // 奇数毫秒向上取整，放大再缩小不会在全图边缘留下 1 毫秒的空隙。
        long width = Math.min(end - start, Math.max(MIN_SPAN, in ? (to - from + 1) / 2 : (to - from) * 2));
        return new TrendWindow(this, focus - width / 2, width);
    }
    TrendWindow move(int direction) {
        long width = to - from;
        return new TrendWindow(this, from + direction * (width / 2), width);
    }
}
