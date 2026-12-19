// SPDX-License-Identifier: GPL-3.0-only
package dev.evoker.homeholdcts;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.util.Log;

/**
 * 1-tap Quick Settings tile for connecting/disconnecting Tailscale via its
 * exported IPNReceiver broadcasts without opening the app.
 */
public final class TailscaleTileService extends TileService {
    private static final String TAG = "ColorGoogleTailscaleTile";
    private static final String TAILSCALE_PKG = "com.tailscale.ipn";
    private static final String TAILSCALE_RECEIVER = "com.tailscale.ipn.IPNReceiver";
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    public void onStartListening() {
        super.onStartListening();
        render(null);
    }

    @Override
    public void onClick() {
        super.onClick();
        if (!isTailscaleInstalled()) {
            render(null);
            return;
        }
        boolean currentlyUp = isVpnActive();
        String action = currentlyUp
                ? "com.tailscale.ipn.DISCONNECT_VPN"
                : "com.tailscale.ipn.CONNECT_VPN";
        try {
            Intent intent = new Intent(action);
            intent.setComponent(new ComponentName(TAILSCALE_PKG, TAILSCALE_RECEIVER));
            intent.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            sendBroadcast(intent);
            Log.i(TAG, "Sent " + action);
            render(currentlyUp ? "Disconnecting…" : "Connecting…");
            ui.removeCallbacksAndMessages(null);
            ui.postDelayed(() -> render(null), 1500L);
            ui.postDelayed(() -> render(null), 3500L);
        } catch (Throwable t) {
            Log.w(TAG, "Failed to toggle Tailscale", t);
            render("Toggle failed");
        }
    }

    @Override
    public void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private boolean isTailscaleInstalled() {
        try {
            getPackageManager().getApplicationInfo(TAILSCALE_PKG, 0);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean isVpnActive() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return false;
        try {
            Network[] networks = cm.getAllNetworks();
            for (Network n : networks) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private void render(String transientSubtitle) {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setLabel("Tailscale");
        if (!isTailscaleInstalled()) {
            tile.setState(Tile.STATE_UNAVAILABLE);
            if (Build.VERSION.SDK_INT >= 29) tile.setSubtitle("Not installed");
            tile.updateTile();
            return;
        }
        boolean up = isVpnActive();
        tile.setState(up ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        if (Build.VERSION.SDK_INT >= 29) {
            tile.setSubtitle(transientSubtitle != null ? transientSubtitle : (up ? "Connected" : "Off"));
        }
        tile.updateTile();
    }
}
