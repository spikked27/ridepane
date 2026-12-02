package com.ridepane.mirror;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ServiceInfo;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.util.Log;
import android.view.WindowManager;
import java.security.SecureRandom;

public final class MirrorService extends Service {
    static final String EXTRA_RESULT = "capture_result";
    static final String EXTRA_DATA = "capture_data";
    static final String EXTRA_HEIGHT = "capture_height";
    static volatile boolean running;
    static volatile String pin = "";
    static volatile String startupError = "";
    static volatile int captureFps;
    private static final String CHANNEL = "ridepane_mirror";
    private HandlerThread captureThread;
    private Handler captureHandler;
    private MediaProjection projection;
    private VirtualDisplay display;
    private volatile HardwareAvcEncoder encoder;
    private volatile H264LocalServer h264Server;
    private int encoderWidth;
    private int encoderHeight;
    private int targetHeight = 720;
    private final ServiceConnection vpnConnection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) { }
        @Override public void onServiceDisconnected(ComponentName name) { }
    };
    private boolean vpnBound;

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (running) return START_NOT_STICKY;
        if (intent == null) { stopSelf(); return START_NOT_STICKY; }
        NotificationManager notifications = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        notifications.createNotificationChannel(new NotificationChannel(CHANNEL, "Ridepane mirroring", NotificationManager.IMPORTANCE_LOW));
        Notification notice = new Notification.Builder(this, CHANNEL).setContentTitle("Ridepane Mirror is sharing your screen")
                .setSmallIcon(R.drawable.ridepane_notification).setOngoing(true).build();
        startForeground(7, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        try {
            startupError = "";
            targetHeight = intent.getIntExtra(EXTRA_HEIGHT, 720) == 1080 ? 1080 : 720;
            pin = String.format(java.util.Locale.US, "%06d", new SecureRandom().nextInt(1_000_000));
            Intent vpn = new Intent(this, AliasVpnService.class);
            startService(vpn);
            vpnBound = bindService(vpn, vpnConnection, Context.BIND_AUTO_CREATE);
            captureThread = new HandlerThread("Ridepane screen capture"); captureThread.start();
            captureHandler = new Handler(captureThread.getLooper());
            MediaProjectionManager manager = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            Intent data = Build.VERSION.SDK_INT >= 33 ? intent.getParcelableExtra(EXTRA_DATA, Intent.class)
                    : intent.getParcelableExtra(EXTRA_DATA);
            if (data == null) throw new IllegalStateException("Screen capture permission missing");
            projection = manager.getMediaProjection(intent.getIntExtra(EXTRA_RESULT, 0), data);
            projection.registerCallback(new MediaProjection.Callback() {
                @Override public void onStop() { stopSelf(); }
                @Override public void onCapturedContentResize(int width, int height) {
                    captureHandler.post(() -> resize(width, height));
                }
            }, captureHandler);
            Point size = new Point(); ((WindowManager) getSystemService(WINDOW_SERVICE)).getDefaultDisplay().getRealSize(size);
            int[] scaled = scale(size.x, size.y);
            h264Server = new H264LocalServer(this, pin);
            createEncoder(scaled[0], scaled[1]);
            h264Server.start();
            display = projection.createVirtualDisplay("Ridepane Mirror", encoder.width(), encoder.height(),
                    getResources().getDisplayMetrics().densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    encoder.surface(), null, captureHandler);
            running = true;
        } catch (Exception error) {
            Log.e("RidepaneMirror", "Could not start mirroring", error);
            startupError = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private int[] scale(int sourceWidth, int sourceHeight) {
        double factor = Math.min(1, Math.min((targetHeight * 16.0 / 9) / sourceWidth,
                (double) targetHeight / sourceHeight));
        return new int[]{Math.max(2, ((int) (sourceWidth * factor)) & ~1), Math.max(2, ((int) (sourceHeight * factor)) & ~1)};
    }

    private void createEncoder(int width, int height) throws Exception {
        encoderWidth = width; encoderHeight = height;
        encoder = new HardwareAvcEncoder(width, height, targetHeight == 1080 ? 4_500_000 : 2_500_000,
                new HardwareAvcEncoder.Listener() {
                    @Override public void onConfig(String codec, int w, int h) {
                        H264LocalServer local = h264Server;
                        if (local != null) local.offerConfig(codec, w, h);
                    }
                    @Override public void onFrame(byte[] annexB, boolean key, long timeUs) {
                        H264LocalServer local = h264Server;
                        if (local != null) local.offerFrame(annexB, key, timeUs);
                        HardwareAvcEncoder current = encoder;
                        if (current != null) captureFps = current.fps();
                    }
                    @Override public void onError(Exception error) {
                        Log.e("RidepaneMirror", "Hardware H.264 encoding stopped", error);
                        startupError = "H.264 encoder stopped: " + error.getMessage();
                        stopSelf();
                    }
                });
        if (h264Server != null) h264Server.setEncoder(encoder);
    }

    private void resize(int sourceWidth, int sourceHeight) {
        if (display == null || sourceWidth < 2 || sourceHeight < 2) return;
        int[] scaled = scale(sourceWidth, sourceHeight);
        if (encoderWidth == scaled[0] && encoderHeight == scaled[1]) return;
        try {
            display.setSurface(null);
            if (encoder != null) encoder.close();
            createEncoder(scaled[0], scaled[1]);
            display.resize(encoder.width(), encoder.height(), getResources().getDisplayMetrics().densityDpi);
            display.setSurface(encoder.surface());
        } catch (Exception error) {
            Log.e("RidepaneMirror", "Could not resize H.264 stream", error);
            startupError = "H.264 resize failed: " + error.getMessage();
            stopSelf();
        }
    }

    @Override public void onDestroy() {
        running = false;
        captureFps = 0;
        if (h264Server != null) h264Server.close();
        if (display != null) display.release();
        if (encoder != null) encoder.close();
        if (projection != null) projection.stop();
        if (captureThread != null) captureThread.quitSafely();
        if (vpnBound) unbindService(vpnConnection);
        stopService(new Intent(this, AliasVpnService.class));
        pin = "";
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
