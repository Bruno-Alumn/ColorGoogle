// SPDX-License-Identifier: GPL-3.0-only
package dev.evoker.homeholdcts;

import java.util.Locale;

/**
 * Narrow, safe matcher for ColorOS / Android repetitive debugging & developer-options
 * nag notifications (USB debugging, Wireless debugging, Developer options, and
 * Phone Manager's "Disallow auto-launch apps" warning).
 */
final class DebugNagFilter {
    static final String PREF_HIDE_DEBUG_NAGS = "dechina_hide_debug_nags";
    static final long SNOOZE_MS = 24L * 60L * 60L * 1000L;

    enum Action { NONE, CANCEL, SNOOZE }

    private DebugNagFilter() {}

    static Action classify(String pkg, int id, boolean ongoing, String title, String text) {
        if (pkg == null) return Action.NONE;
        String combined = ((title == null ? "" : title) + "\n" + (text == null ? "" : text))
                .toLowerCase(Locale.ROOT);

        if ("com.coloros.phonemanager".equals(pkg)) {
            if (id == 4004 || id == 4003
                    || matchesDebugKeyword(combined)
                    || combined.contains("auto-launch")
                    || combined.contains("auto launch")
                    || combined.contains("自启动")) {
                return ongoing ? Action.SNOOZE : Action.CANCEL;
            }
            return Action.NONE;
        }

        if ("com.android.systemui".equals(pkg)
                || "com.android.settings".equals(pkg)
                || "android".equals(pkg)
                || "com.oplus.battery".equals(pkg)) {
            if (matchesDebugKeyword(combined) || matchesSelfOverlayAlert(pkg, combined)) {
                return ongoing ? Action.SNOOZE : Action.CANCEL;
            }
        }
        return Action.NONE;
    }

    private static boolean matchesSelfOverlayAlert(String pkg, String s) {
        if (!"android".equals(pkg)) return false;
        return (s.contains("colorgoogle") || s.contains("homeholdcts"))
                && (s.contains("displaying over other apps") || s.contains("在其他应用上层显示")
                || s.contains("悬浮窗"));
    }

    private static boolean matchesDebugKeyword(String s) {
        return s.contains("usb debugging")
                || s.contains("wireless debugging")
                || s.contains("developer options")
                || s.contains("usb调试")
                || s.contains("usb 调试")
                || s.contains("无线调试")
                || s.contains("开发者选项");
    }
}
