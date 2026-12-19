// SPDX-License-Identifier: GPL-3.0-only
package dev.evoker.homeholdcts;

import java.util.Locale;

/**
 * Pure-Java routing policy for intercepting ColorOS CN OEM browser/store launches
 * (which ColorOS 17 blocks from being disabled via pm disable-user) and redirecting
 * them to the user's default browser or Google Play Store.
 */
final class OemRedirectRoute {
    static final String PREF_ENABLED = "oem_redirect_enabled";
    static final String PREF_WESTERN_NOTIFS = "dechina_western_notifs";
    static final String PREF_SILENCE_ADS = "dechina_silence_ads";

    static final String OEM_BROWSER = "com.heytap.browser";
    static final String OEM_MARKET = "com.heytap.market";
    static final String PLAY_STORE = "com.android.vending";

    enum Kind { BROWSER, PLAY_STORE }

    static final class Redirect {
        final Kind kind;
        final String uri;
        Redirect(Kind kind, String uri) {
            this.kind = kind;
            this.uri = uri;
        }
    }

    private boolean enabled;
    private long lastAccepted = Long.MIN_VALUE;

    synchronized void configure(boolean next) {
        enabled = next;
    }

    synchronized boolean enabled() {
        return enabled;
    }

    synchronized boolean accept(long now) {
        if (!enabled || (lastAccepted != Long.MIN_VALUE && now - lastAccepted < 600)) return false;
        lastAccepted = now;
        return true;
    }

    static boolean needsController(boolean desktop, boolean power, boolean oemRedirect) {
        return desktop || power || oemRedirect;
    }

    static Redirect classify(String pkg, String action, String dataUri) {
        if (pkg == null) return null;
        if (OEM_BROWSER.equals(pkg)) {
            if (isHttpUrl(dataUri)) {
                return new Redirect(Kind.BROWSER, dataUri);
            }
            if ("android.intent.action.MAIN".equals(action)) {
                return new Redirect(Kind.BROWSER, null);
            }
            return null;
        }
        if (OEM_MARKET.equals(pkg)) {
            if (dataUri != null) {
                String lower = dataUri.toLowerCase(Locale.ROOT);
                if (lower.startsWith("market://") || lower.startsWith("https://play.google.com/")
                        || lower.startsWith("http://play.google.com/")) {
                    return new Redirect(Kind.PLAY_STORE, dataUri);
                }
                String extracted = extractPackageParam(dataUri);
                if (extracted != null) {
                    return new Redirect(Kind.PLAY_STORE, "market://details?id=" + extracted);
                }
                if (lower.startsWith("softmarket://") || lower.startsWith("oaps://")) {
                    return new Redirect(Kind.PLAY_STORE, null);
                }
            }
            if ("android.intent.action.MAIN".equals(action)
                    || "com.oppo.main.ACTION_LAUNCH".equals(action)) {
                return new Redirect(Kind.PLAY_STORE, null);
            }
            return null;
        }
        return null;
    }

    static boolean isHttpUrl(String uri) {
        if (uri == null) return false;
        String lower = uri.toLowerCase(Locale.ROOT);
        return lower.startsWith("https://") || lower.startsWith("http://");
    }

    static String extractPackageParam(String uri) {
        if (uri == null) return null;
        int q = uri.indexOf('?');
        if (q < 0 || q + 1 >= uri.length()) return null;
        String query = uri.substring(q + 1);
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0 || eq + 1 >= pair.length()) continue;
            String key = pair.substring(0, eq).toLowerCase(Locale.ROOT);
            if ("id".equals(key) || "pkg".equals(key) || "packagename".equals(key) || "package".equals(key)) {
                String value = pair.substring(eq + 1).trim();
                if (isValidPackageName(value)) return value;
            }
        }
        return null;
    }

    private static boolean isValidPackageName(String value) {
        if (value == null || value.length() < 3 || value.length() > 128 || !value.contains(".")) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_';
            if (!ok) return false;
        }
        return true;
    }
}
