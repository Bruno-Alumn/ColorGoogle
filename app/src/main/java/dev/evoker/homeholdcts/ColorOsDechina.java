// SPDX-License-Identifier: GPL-3.0-only
package dev.evoker.homeholdcts;

import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.Settings;

/**
 * Curated, rootless ColorOS CN de-bloat and notification-reliability rules.
 * Never removes or disables core system/wallet/search/installer packages.
 */
final class ColorOsDechina {
    static final String[] WESTERN_NOTIFICATION_APPS = {
            "com.whatsapp",
            "com.whatsapp.w4b",
            "com.discord",
            "com.google.android.gm",
            "com.instagram.android",
            "org.telegram.messenger",
            "org.thoughtcrime.securesms",
            "com.Slack",
            "com.microsoft.office.outlook",
            "com.microsoft.teams",
            "ch.protonmail.android",
            "com.facebook.orca",
            "com.snapchat.android",
            "com.tailscale.ipn",
            "io.github.brunoalumn.tailclip",
            "com.google.android.apps.walletnfcrel",
            "com.android.vending"
    };

    static final String[] REMOVE_FROM_DOZE_BLOAT = {
            "com.heytap.market",
            "com.heytap.browser",
            "com.heytap.pictorial"
    };

    static final String[] SECURE_AD_KEYS = {
            "key_recommend_service",
            "settings_personalize_recommendations",
            "qs_scene_recommendation_enable",
            "operation_manual_recommended_settings"
    };

    static final String[] SYSTEM_AD_KEYS = {
            "oplus_intelligent_recommend_show",
            "keyguard_apk_show_pictorial",
            "oplus_customize_cta_update_pictorial"
    };

    private ColorOsDechina() {}

    static boolean applySilenceAdsSecure(Context context) {
        if (context == null) return false;
        if (context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS")
                != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        boolean any = false;
        for (String key : SECURE_AD_KEYS) {
            try {
                Settings.Secure.putInt(context.getContentResolver(), key, 0);
                any = true;
            } catch (Throwable ignored) {}
        }
        return any;
    }
}
