package com.bjut.batterydiary;

import android.app.usage.UsageEvents;
import android.os.Build;
import java.util.ArrayList;
import java.util.List;

import static android.app.usage.UsageEvents.Event.*;
import static com.bjut.batterydiary.UsageReport.Span;

/** Replays only the missing part of a recording. No synthetic battery readings. */
final class GapRecovery {
    static final long LIMIT = Analysis.DAY;
    final List<Span> spans = new ArrayList<>();
    ForegroundActivity ongoing;

    static boolean eligible(Sample a, Sample b) {
        return Analysis.gap(a, b) && b.time - a.time <= LIMIT;
    }

    // On older Android releases UsageEvents does not expose lock/screen boundaries.
    static GapRecovery replay(Sample a, Sample b, ForegroundActivity previous, UsageEvents events) {
        GapRecovery result = new GapRecovery();
        if (Build.VERSION.SDK_INT < 28 || !eligible(a, b)) return result;
        boolean unlocked = a.screen == Sample.UNLOCKED;
        ForegroundActivity active = unlocked ? previous : null;
        boolean resumed = false;
        long start = a.time, last = a.time;
        UsageEvents.Event e = new UsageEvents.Event();
        while (events.hasNextEvent() && events.getNextEvent(e)) {
            long time = e.getTimeStamp();
            if (time < a.time) continue;
            if (time > b.time || time < last) return new GapRecovery();
            last = time;
            int type = e.getEventType();
            if (type == DEVICE_SHUTDOWN || type == DEVICE_STARTUP) return new GapRecovery();
            String pkg = e.getPackageName();
            if (type == SCREEN_NON_INTERACTIVE || type == KEYGUARD_SHOWN) {
                if (unlocked && resumed && time > start) result.spans.add(new Span(start, time, active.pkg, true));
                active = null;
                unlocked = resumed = false;
            } else if (type == KEYGUARD_HIDDEN) {
                if (!unlocked) start = time;
                unlocked = true;
            } else if (pkg != null && !pkg.isEmpty() && type == MOVE_TO_FOREGROUND) {
                ForegroundActivity next = new ForegroundActivity(pkg, e.getClassName());
                if (resumed && pkg.equals(active.pkg)) { active = next; continue; }
                if (unlocked && resumed && time > start) result.spans.add(new Span(start, time, active.pkg, true));
                active = next;
                start = time;
                resumed = true;
            } else if (active != null && active.endedBy(e)) {
                // A matching pause can confirm an app already observed at the left endpoint.
                if (unlocked && time > start) result.spans.add(new Span(start, time, active.pkg, true));
                active = null;
                resumed = false;
            }
        }
        // An empty event stream never extends a stale app to the right endpoint.
        if (unlocked && resumed && b.screen == Sample.UNLOCKED) {
            if (b.time > start) result.spans.add(new Span(start, b.time, active.pkg, true));
            result.ongoing = active;
        }
        return result;
    }
}
