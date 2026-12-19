// SPDX-License-Identifier: GPL-3.0-only
package dev.evoker.homeholdcts;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.PowerManager;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.util.Log;

/**
 * Quick Settings tile that keeps the display awake while reading/working on the
 * inner screen, and automatically releases itself as soon as the user locks the phone.
 */
public final class CaffeinateTileService extends TileService {
    private static final String TAG = "ColorGoogleCaffeine";
    private static final long MAX_DURATION_MS = 4L * 60L * 60L * 1000L;

    private static final Object LOCK = new Object();
    private static PowerManager.WakeLock wakeLock;
    private static BroadcastReceiver screenOffReceiver;

    static boolean isActive() {
        synchronized (LOCK) {
            return wakeLock != null && wakeLock.isHeld();
        }
    }

    @SuppressWarnings("deprecation")
    static boolean toggle(Context context) {
        Context app = context.getApplicationContext();
        synchronized (LOCK) {
            if (wakeLock != null && wakeLock.isHeld()) {
                releaseLocked(app);
                return false;
            }
            PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
            if (pm == null) return false;
            PowerManager.WakeLock wl = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ON_AFTER_RELEASE,
                    "ColorGoogle:Caffeinate");
            wl.setReferenceCounted(false);
            wl.acquire(MAX_DURATION_MS);
            wakeLock = wl;
            if (screenOffReceiver == null) {
                screenOffReceiver = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context c, Intent intent) {
                        if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                            synchronized (LOCK) {
                                releaseLocked(c.getApplicationContext());
                            }
                            requestUpdate(c.getApplicationContext());
                        }
                    }
                };
                IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
                if (Build.VERSION.SDK_INT >= 33) {
                    app.registerReceiver(screenOffReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
                } else {
                    app.registerReceiver(screenOffReceiver, filter);
                }
            }
            Log.i(TAG, "Caffeinate acquired (auto-releases on screen lock)");
            return true;
        }
    }

    private static void releaseLocked(Context app) {
        if (wakeLock != null) {
            try {
                if (wakeLock.isHeld()) wakeLock.release();
            } catch (Throwable ignored) {}
            wakeLock = null;
        }
        if (screenOffReceiver != null) {
            try {
                app.unregisterReceiver(screenOffReceiver);
            } catch (Throwable ignored) {}
            screenOffReceiver = null;
        }
        Log.i(TAG, "Caffeinate released");
    }

    private static void requestUpdate(Context app) {
        try {
            TileService.requestListeningState(app,
                    new ComponentName(app, CaffeinateTileService.class));
        } catch (Throwable ignored) {}
    }

    @Override
    public void onStartListening() {
        super.onStartListening();
        render(isActive());
    }

    @Override
    public void onClick() {
        super.onClick();
        boolean active = toggle(this);
        render(active);
    }

    private void render(boolean active) {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setLabel("Caffeinate");
        if (Build.VERSION.SDK_INT >= 29) {
            tile.setSubtitle(active ? "Awake until lock" : "Off");
        }
        tile.setState(active ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.updateTile();
    }
}
