package com.ridepane.mirror;

import android.content.Intent;
import android.net.VpnService;
import android.os.Binder;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.system.OsConstants;
import android.util.Log;
import java.net.NetworkInterface;
import java.util.Collections;

/** Adds a public-shaped local address for car browsers that reject private LAN IPs. */
public final class AliasVpnService extends VpnService {
    public static final String ADDRESS = "100.99.9.10";
    private static final String PLACEHOLDER = "100.99.9.11";
    public static volatile boolean ready;
    private ParcelFileDescriptor anchor;
    private ParcelFileDescriptor retained;
    private ParcelFileDescriptor placeholder;
    private final IBinder binder = new Binder();

    @Override public IBinder onBind(Intent intent) {
        return intent != null && SERVICE_INTERFACE.equals(intent.getAction()) ? super.onBind(intent) : binder;
    }

    @Override public synchronized int onStartCommand(Intent intent, int flags, int startId) {
        closeTunnel();
        try {
            anchor = tunnel(ADDRESS);
            retained = anchor.dup();
            // A second tunnel keeps Android's VPN slot active while retaining the address above.
            placeholder = tunnel(PLACEHOLDER);
            for (NetworkInterface iface : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (Collections.list(iface.getInetAddresses()).stream().anyMatch(a -> ADDRESS.equals(a.getHostAddress()))) {
                    ready = true; break;
                }
            }
        } catch (Exception error) {
            Log.e("RidepaneMirror", "Local address failed", error);
            closeTunnel();
        }
        return START_STICKY;
    }

    private ParcelFileDescriptor tunnel(String address) {
        return new Builder().setSession("Ridepane Mirror local address")
                .allowFamily(OsConstants.AF_INET).allowFamily(OsConstants.AF_INET6).allowBypass()
                .addAddress(address, 32).addRoute(address, 32).establish();
    }

    private synchronized void closeTunnel() {
        ready = false;
        for (ParcelFileDescriptor fd : new ParcelFileDescriptor[]{placeholder, retained, anchor}) {
            if (fd != null) try { fd.close(); } catch (Exception ignored) { }
        }
        placeholder = retained = anchor = null;
    }

    @Override public void onRevoke() { closeTunnel(); super.onRevoke(); }
    @Override public void onDestroy() { closeTunnel(); super.onDestroy(); }
}
