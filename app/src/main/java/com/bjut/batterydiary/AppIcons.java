package com.bjut.batterydiary;

import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Only load icons for displayed rows. Keep the initial if the package is no longer visible. */
final class AppIcons {
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> cache = new LruCache<>(32);

    void bind(TextView target, String pkg, int size) {
        Bitmap cached = cache.get(pkg);
        if (cached != null) {
            display(target, cached);
            return;
        }
        PackageManager pm = target.getContext().getApplicationContext().getPackageManager();
        WeakReference<TextView> ref = new WeakReference<>(target);
        WORKER.execute(() -> {
            if (ref.get() == null) return;
            try {
                Drawable icon = pm.getApplicationIcon(pkg);
                if (icon == null) return;
                Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
                icon.setBounds(0, 0, size, size);
                icon.draw(new Canvas(bitmap));
                cache.put(pkg, bitmap);
                main.post(() -> {
                    TextView view = ref.get();
                    if (view != null && view.isAttachedToWindow()) display(view, bitmap);
                });
            } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
                // Removed, hidden, or unreadable resource. The text placeholder is already visible.
            }
        });
    }
    private static void display(TextView target, Bitmap bitmap) {
        target.setText("");
        target.setBackground(new BitmapDrawable(target.getResources(), bitmap));
    }
}
