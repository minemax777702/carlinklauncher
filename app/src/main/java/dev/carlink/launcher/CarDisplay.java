package dev.carlink.launcher;

import android.app.Activity;
import android.app.Presentation;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;

final class CarDisplay implements AutoCloseable {
    private final Activity host;
    private VirtualDisplay display;
    private Presentation window;
    private View panel;
    private long down = -1;

    CarDisplay(Activity host, Surface surface, int width, int height) {
        this.host = host;
        DisplayManager manager = host.getSystemService(DisplayManager.class);
        display = manager.createVirtualDisplay("CarLink", width, height, 160, surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION |
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY);
        if (display == null) throw new IllegalStateException("VirtualDisplay unavailable");
        try {
            window = new Presentation(host, display.getDisplay(),
                    android.R.style.Theme_Material_NoActionBar_Fullscreen);
            panel = Dashboard.createPanel(window.getContext());
            window.setContentView(panel);
            window.show();
        } catch (RuntimeException error) {
            close();
            throw error;
        }
    }

    void touch(int action, float x, float y, int width, int height) {
        if (width <= 0 || height <= 0 || !(x >= 0 && x < width && y >= 0 && y < height)
                || action < 0 || action > MotionEvent.ACTION_CANCEL) return;
        host.runOnUiThread(() -> {
            View view = panel;
            if (view == null || !view.isLaidOut()) return;
            long now = SystemClock.uptimeMillis();
            if (action == MotionEvent.ACTION_DOWN) down = now;
            if (down < 0) return;
            MotionEvent event = MotionEvent.obtain(down, now, action,
                    x * view.getWidth() / width, y * view.getHeight() / height, 0);
            try {
                view.dispatchTouchEvent(event);
            } finally {
                event.recycle();
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) down = -1;
            }
        });
    }

    @Override public void close() {
        panel = null;
        try {
            if (window != null) window.dismiss();
        } finally {
            window = null;
            if (display != null) display.release();
            display = null;
        }
    }
}
