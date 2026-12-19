// SPDX-License-Identifier: GPL-3.0-only
package dev.evoker.homeholdcts;

import android.app.Notification;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

/**
 * Lightweight system-bound listener so ColorOS does not defer boot recovery
 * for minutes under DEFER_BY_OPLUS on BOOT_COMPLETED, and optionally dismisses
 * ColorOS / Android repetitive USB-debugging & Developer-options nag notifications.
 */
public class BootNotificationListener extends NotificationListenerService {
    private static final String TAG = "ColorGoogleBoot";
    static final String PREF_BOOT_AUTO_TAILSCALE = "boot_auto_tailscale";
    private static volatile BootNotificationListener activeInstance;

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

    static void sweepNow() {
        BootNotificationListener listener = activeInstance;
        if (listener != null) {
            listener.sweepDebugNags();
        }
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        activeInstance = this;
        if (RunIntent.enabled(this)) {
            Log.i(TAG, "NotificationListener connected; starting watcher");
            RestartReceiver.startWatcher(this);
            WatcherRescueJobService.ensureScheduled(this);
        }
        connectTailscaleOncePerBoot();
        sweepDebugNags();
    }

    @Override
    public void onListenerDisconnected() {
        if (activeInstance == this) activeInstance = null;
        super.onListenerDisconnected();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) return;
        maybeDismissNag(sbn);
    }

    private boolean hideDebugNagsEnabled() {
        return getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE)
                .getBoolean(DebugNagFilter.PREF_HIDE_DEBUG_NAGS, true);
    }

    private void sweepDebugNags() {
        if (!hideDebugNagsEnabled()) return;
        try {
            StatusBarNotification[] active = getActiveNotifications();
            if (active == null) return;
            for (StatusBarNotification sbn : active) {
                maybeDismissNag(sbn);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed to sweep active debug nags", t);
        }
    }

    private void maybeDismissNag(StatusBarNotification sbn) {
        if (!hideDebugNagsEnabled() || sbn == null) return;
        Notification n = sbn.getNotification();
        if (n == null) return;
        Bundle extras = n.extras;
        CharSequence titleCs = extras != null ? extras.getCharSequence(Notification.EXTRA_TITLE) : null;
        CharSequence textCs = extras != null ? extras.getCharSequence(Notification.EXTRA_TEXT) : null;
        boolean ongoing = sbn.isOngoing() || (n.flags & Notification.FLAG_NO_CLEAR) != 0;
        DebugNagFilter.Action action = DebugNagFilter.classify(
                sbn.getPackageName(),
                sbn.getId(),
                ongoing,
                titleCs == null ? "" : titleCs.toString(),
                textCs == null ? "" : textCs.toString());
        if (action == DebugNagFilter.Action.CANCEL) {
            try {
                cancelNotification(sbn.getKey());
                Log.i(TAG, "Dismissed debug nag: " + sbn.getPackageName() + " id=" + sbn.getId());
            } catch (Throwable ignored) {}
        } else if (action == DebugNagFilter.Action.SNOOZE && Build.VERSION.SDK_INT >= 26) {
            try {
                snoozeNotification(sbn.getKey(), DebugNagFilter.SNOOZE_MS);
                Log.i(TAG, "Snoozed ongoing debug nag: " + sbn.getPackageName() + " id=" + sbn.getId());
            } catch (Throwable ignored) {}
        }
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
