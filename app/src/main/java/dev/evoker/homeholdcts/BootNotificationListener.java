// SPDX-License-Identifier: GPL-3.0-only
package dev.evoker.homeholdcts;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.util.Log;

/**
 * Lightweight system-bound listener so ColorOS does not defer boot recovery
 * for minutes under DEFER_BY_OPLUS on BOOT_COMPLETED.
 */
public class BootNotificationListener extends NotificationListenerService {
    private static final String TAG = "ColorGoogleBoot";
    static final String PREF_BOOT_AUTO_TAILSCALE = "boot_auto_tailscale";

    static boolean isEnabled(Context context) {
        String flat = Settings.Secure.getString(
                context.getContentResolver(), "enabled_notification_listeners");
        if (flat == null || flat.isEmpty()) return false;
        String target = new ComponentName(context, BootNotificationListener.class).flattenToString();
        String shortTarget = new ComponentName(context, BootNotificationListener.class).flattenToShortString();
        for (String entry : flat.split(":")) {
            if (target.equals(entry) || shortTarget.equals(entry)) return true;
        }
        return false;
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        if (RunIntent.enabled(this)) {
            Log.i(TAG, "NotificationListener connected; starting watcher");
            RestartReceiver.startWatcher(this);
            WatcherRescueJobService.ensureScheduled(this);
        }
        connectTailscaleOncePerBoot();
    }

    private void connectTailscaleOncePerBoot() {
        SharedPreferences appPrefs = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE);
        if (!appPrefs.getBoolean(PREF_BOOT_AUTO_TAILSCALE, false)) {
            return;
        }
        try {
            int bootCount = Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, -1);
            SharedPreferences bootPrefs = getSharedPreferences("boot_tasks", MODE_PRIVATE);
            int lastBoot = bootPrefs.getInt("tailscale_boot_count", -2);
            if (bootCount != -1 && bootCount == lastBoot) {
                return;
            }
            bootPrefs.edit().putInt("tailscale_boot_count", bootCount).apply();
            sendTailscaleConnect();
            // Retry once after 6s in case Wi-Fi finishes connecting after unlock.
            new Handler(Looper.getMainLooper()).postDelayed(this::sendTailscaleConnect, 6000L);
        } catch (Throwable t) {
            Log.w(TAG, "Failed to schedule Tailscale auto-connect", t);
        }
    }

    private void sendTailscaleConnect() {
        try {
            Intent vpn = new Intent("com.tailscale.ipn.CONNECT_VPN");
            vpn.setComponent(new ComponentName("com.tailscale.ipn", "com.tailscale.ipn.IPNReceiver"));
            vpn.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            sendBroadcast(vpn);
            Log.i(TAG, "Sent com.tailscale.ipn.CONNECT_VPN broadcast");
        } catch (Throwable t) {
            Log.w(TAG, "Failed to send Tailscale CONNECT_VPN", t);
        }
    }
}
