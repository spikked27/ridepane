package com.ridepane.mirror;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.net.VpnService;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.ByteArrayOutputStream;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.List;

public final class MainActivity extends Activity {
    private static final int VPN_REQUEST = 1;
    private static final int CAPTURE_REQUEST = 2;
    private static final int CERT_REQUEST = 3;
    private int pendingHeight = 720;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView status;
    private TextView touchStatus;
    private final Runnable refresh = new Runnable() {
        @Override public void run() { updateStatus(); handler.postDelayed(this, 1000); }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.rgb(8, 20, 28));
        getWindow().setNavigationBarColor(Color.rgb(8, 20, 28));
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(24), dp(32), dp(24), dp(24));
        page.setBackgroundColor(Color.rgb(8, 20, 28));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ridepane_icon);
        LinearLayout.LayoutParams iconSize = new LinearLayout.LayoutParams(dp(88), dp(88));
        iconSize.gravity = Gravity.CENTER_HORIZONTAL;
        page.addView(logo, iconSize);
        addText(page, "Ridepane Mirror · 0.2.1", 28, Color.WHITE, 22);
        addText(page, "Share this Android screen directly with your Tesla browser over the phone hotspot.", 16, 0xffc2d6d8, 18);
        status = addText(page, "Preparing…", 16, 0xff79e6d3, 22);
        touchStatus = addText(page, "Checking touch control…", 16, 0xffffd795, 12);
        Button start = button("Start H.264 · 1080p / 30 fps");
        start.setOnClickListener(v -> startMirroring(1080));
        page.addView(start);
        Button balanced = button("Start H.264 · 720p / 30 fps");
        balanced.setOnClickListener(v -> startMirroring(720));
        page.addView(balanced);
        Button stop = button("Stop mirroring");
        stop.setOnClickListener(v -> stopService(new Intent(this, MirrorService.class)));
        page.addView(stop);
        Button importCert = button("Optional HTTPS certificate");
        importCert.setOnClickListener(v -> {
            Intent choose = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            choose.setType("*/*"); choose.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(choose, CERT_REQUEST);
        });
        page.addView(importCert);
        addText(page, "To control the phone from the Tesla: 1. Open Accessibility below. 2. Find Installed apps or Downloaded apps. 3. Select Ridepane Mirror. 4. Turn on Use Ridepane Mirror and approve the prompt. Return here and wait for Touch control: READY. If Android says Restricted setting, open App info below, tap the three-dot menu, choose Allow restricted settings, then repeat the Accessibility step.", 14, 0xffc2d6d8, 14);
        Button touch = button("Open Accessibility settings");
        touch.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        page.addView(touch);
        Button appInfo = button("Open Ridepane Mirror app info");
        appInfo.setOnClickListener(v -> {
            Intent settings = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName()));
            try { startActivity(settings); } catch (ActivityNotFoundException ignored) { }
        });
        page.addView(appInfo);
        Button testTouch = button("Test touch on phone: go Home");
        testTouch.setOnClickListener(v -> {
            boolean accepted = MirrorAccessibilityService.control("home", 0, 0, 0, 0, 200);
            Toast.makeText(this, accepted ? "Android accepted Home" : "Android rejected Home; check Accessibility",
                    Toast.LENGTH_LONG).show();
            updateStatus();
        });
        page.addView(testTouch);
        addText(page, "Connect the car to this phone's hotspot. Start mirroring on the phone, then open the displayed address in the Tesla browser. Enter the six-digit code shown here. For local playback, use your password-protected hotspot. Test video in Park. Audio can play from the phone through the Tesla's Bluetooth source.", 14, 0xffa8c0c4, 22);
        scroll.addView(page);
        setContentView(scroll);
    }

    private void startMirroring(int height) {
        pendingHeight = height;
        requestVpn();
    }

    private void requestVpn() {
        Intent consent = VpnService.prepare(this);
        if (consent != null) startActivityForResult(consent, VPN_REQUEST);
        else requestCapture();
    }

    private void requestCapture() {
        MediaProjectionManager manager = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        startActivityForResult(manager.createScreenCaptureIntent(), CAPTURE_REQUEST);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == CERT_REQUEST && result == RESULT_OK && data != null) {
            try {
                byte[] certificate;
                try (InputStream input = getContentResolver().openInputStream(data.getData())) {
                    if (input == null) throw new IllegalStateException("Cannot read certificate file");
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    byte[] chunk = new byte[8192]; int count;
                    while ((count = input.read(chunk)) != -1) {
                        if (bytes.size() + count > 256_000) throw new IllegalArgumentException("Certificate file is too large");
                        bytes.write(chunk, 0, count);
                    }
                    certificate = bytes.toByteArray();
                }
                EditText password = new EditText(this);
                password.setHint("Certificate password");
                password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
                byte[] imported = certificate;
                new AlertDialog.Builder(this).setTitle("Import Ridepane certificate")
                        .setMessage("Enter the password supplied with the certificate. Leave it blank only if the file has no password.")
                        .setView(password).setNegativeButton("Cancel", null)
                        .setPositiveButton("Import", (dialog, which) -> importCertificate(imported,
                                password.getText().toString().toCharArray())).show();
            } catch (Exception error) {
                Toast.makeText(this, "Certificate import failed: " + error.getMessage(), Toast.LENGTH_LONG).show();
            }
            return;
        }
        if (request == VPN_REQUEST && result == RESULT_OK) requestCapture();
        if (request == CAPTURE_REQUEST && result == RESULT_OK && data != null) {
            Intent service = new Intent(this, MirrorService.class);
            service.putExtra(MirrorService.EXTRA_RESULT, result);
            service.putExtra(MirrorService.EXTRA_DATA, data);
            service.putExtra(MirrorService.EXTRA_HEIGHT, pendingHeight);
            startForegroundService(service);
        }
    }

    private void importCertificate(byte[] certificate, char[] password) {
        try {
                KeyStore store = KeyStore.getInstance("PKCS12");
                store.load(new java.io.ByteArrayInputStream(certificate), password);
                KeyStore imported = KeyStore.getInstance("PKCS12");
                imported.load(null, new char[0]);
                boolean matching = false;
                java.util.Enumeration<String> aliases = store.aliases();
                while (aliases.hasMoreElements()) {
                    String alias = aliases.nextElement();
                    if (!store.isKeyEntry(alias) || !(store.getCertificate(alias) instanceof X509Certificate)) continue;
                    X509Certificate cert = (X509Certificate) store.getCertificate(alias);
                    cert.checkValidity();
                    Collection<List<?>> names = cert.getSubjectAlternativeNames();
                    if (names != null) for (List<?> name : names)
                        if (name.size() >= 2 && Integer.valueOf(2).equals(name.get(0))
                                && H264LocalServer.HOST.equalsIgnoreCase(String.valueOf(name.get(1)))) {
                            java.security.Key key = store.getKey(alias, password);
                            if (!(key instanceof java.security.PrivateKey))
                                throw new IllegalArgumentException("Certificate has no private key");
                            imported.setKeyEntry("mirror", key, new char[0], store.getCertificateChain(alias));
                            matching = true;
                        }
                }
                if (!matching) throw new IllegalArgumentException("Certificate must cover " + H264LocalServer.HOST);
                try (OutputStream output = openFileOutput(H264LocalServer.CERT_FILE, MODE_PRIVATE)) {
                    imported.store(output, new char[0]);
                }
                Toast.makeText(this, "Secure mirror certificate imported", Toast.LENGTH_LONG).show();
        } catch (Exception error) {
            Toast.makeText(this, "Certificate import failed: " + error.getMessage(), Toast.LENGTH_LONG).show();
        }
        java.util.Arrays.fill(password, '\0');
        updateStatus();
    }

    @Override protected void onResume() { super.onResume(); handler.post(refresh); }
    @Override protected void onPause() { handler.removeCallbacks(refresh); super.onPause(); }

    private void updateStatus() {
        if (MirrorService.running) {
            status.setText("Open " + H264LocalServer.address(this) + " on the car\nCode: " + MirrorService.pin
                    + "\n" + (AliasVpnService.ready ? "Local address ready" : "Local address starting or unavailable")
                    + "\nHardware H.264 · phone " + MirrorService.captureFps + " fps");
        } else status.setText("Stopped. Turn on your hotspot, then start H.264."
                + (MirrorService.startupError.isEmpty() ? "" : "\nLast error: " + MirrorService.startupError));
        boolean touchReady = MirrorAccessibilityService.available();
        long commands = MirrorAccessibilityService.commandCount();
        touchStatus.setText((touchReady ? "Touch control: READY" : "Touch control: OFF — complete the Accessibility steps below")
                + (commands == 0 ? "\nNo commands received yet" : "\nCommands: " + commands + " · Last: "
                + MirrorAccessibilityService.lastCommand() + " · Android "
                + (MirrorAccessibilityService.lastAccepted() ? "accepted" : "rejected")));
        touchStatus.setTextColor(touchReady ? 0xff79e6d3 : 0xffffd795);
    }

    private int dp(int pixels) { return Math.round(pixels * getResources().getDisplayMetrics().density); }
    private TextView addText(LinearLayout page, String value, int size, int color, int bottom) {
        TextView text = new TextView(this);
        text.setText(value); text.setTextSize(size); text.setTextColor(color);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(bottom); page.addView(text, params);
        return text;
    }
    private Button button(String label) {
        Button button = new Button(this); button.setText(label); button.setAllCaps(false);
        return button;
    }
}
