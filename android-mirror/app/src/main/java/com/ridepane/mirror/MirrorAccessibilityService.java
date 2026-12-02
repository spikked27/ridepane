package com.ridepane.mirror;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.Point;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

public final class MirrorAccessibilityService extends AccessibilityService {
    private static volatile MirrorAccessibilityService active;
    private static volatile long commandCount;
    private static volatile String lastCommand = "none";
    private static volatile boolean lastAccepted;
    private final Handler main = new Handler(Looper.getMainLooper());

    static boolean available() { return active != null; }
    static long commandCount() { return commandCount; }
    static String lastCommand() { return lastCommand; }
    static boolean lastAccepted() { return lastAccepted; }

    static boolean control(String action, float x1, float y1, float x2, float y2, long duration) {
        MirrorAccessibilityService service = active;
        boolean accepted = false;
        if (service != null) {
            FutureTask<Boolean> task = new FutureTask<>(() -> service.execute(action, x1, y1, x2, y2, duration));
            if (Looper.myLooper() == Looper.getMainLooper()) task.run();
            else service.main.post(task);
            try { accepted = task.get(2, TimeUnit.SECONDS); }
            catch (Exception ignored) { task.cancel(false); }
        }
        commandCount++;
        lastCommand = action;
        lastAccepted = accepted;
        return accepted;
    }

    private boolean execute(String action, float x1, float y1, float x2, float y2, long duration) {
        if (active != this) return false;
        if ("back".equals(action)) return performGlobalAction(GLOBAL_ACTION_BACK);
        if ("home".equals(action)) return performGlobalAction(GLOBAL_ACTION_HOME);
        if (!"tap".equals(action) && !"swipe".equals(action)) return false;
        WindowManager window = (WindowManager) getSystemService(WINDOW_SERVICE);
        Point size = new Point(); window.getDefaultDisplay().getRealSize(size);
        Path path = new Path();
        path.moveTo(Math.max(0, Math.min(size.x - 1, x1 * size.x)), Math.max(0, Math.min(size.y - 1, y1 * size.y)));
        if ("swipe".equals(action))
            path.lineTo(Math.max(0, Math.min(size.x - 1, x2 * size.x)), Math.max(0, Math.min(size.y - 1, y2 * size.y)));
        GestureDescription gesture = new GestureDescription.Builder()
            .addStroke(new GestureDescription.StrokeDescription(path, 0,
                "tap".equals(action) ? 60 : Math.max(100, Math.min(duration, 1200)))).build();
        return dispatchGesture(gesture, null, null);
    }

    @Override protected void onServiceConnected() { super.onServiceConnected(); active = this; }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }
    @Override public void onInterrupt() { }
    @Override public void onDestroy() { if (active == this) active = null; super.onDestroy(); }
}
