package com.bjut.batterydiary;

import android.app.usage.UsageEvents.Event;
import android.os.Build;

/** Ephemeral activity identity. Only the package is written to the usage journal. */
final class ForegroundActivity {
    final String pkg;
    private final String screen;

    ForegroundActivity(String pkg, String screen) {
        this.pkg = pkg;
        this.screen = screen;
    }

    // An old screen's pause/stop can arrive after the new screen has resumed, even in
    // another ten-minute batch. If Android withholds class names we only know the package.
    boolean endedBy(Event event) {
        int type = event.getEventType();
        boolean stopped = Build.VERSION.SDK_INT >= 29 && type == Event.ACTIVITY_STOPPED;
        if ((!stopped && type != Event.MOVE_TO_BACKGROUND) || !pkg.equals(event.getPackageName())) return false;
        String ended = event.getClassName();
        return screen == null || screen.isEmpty() || ended == null || ended.isEmpty() || screen.equals(ended);
    }
}
