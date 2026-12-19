#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# One-shot USB ADB setup for ColorGoogle on ColorOS 17 CN (e.g., OPPO Find N5 PKH110).
# Usage: ./tools/setup-coloros17.sh [path/to/app-debug.apk]
set -euo pipefail

PKG="dev.evoker.homeholdcts"
ASSISTANT="com.google.android.googlequicksearchbox/com.google.android.voiceinteraction.GsaVoiceInteractionService"
ADB="${ADB:-adb}"
if ! command -v "$ADB" >/dev/null 2>&1 && [ -x "$HOME/Library/Android/sdk/platform-tools/adb" ]; then
  ADB="$HOME/Library/Android/sdk/platform-tools/adb"
fi

echo "== Waiting for device over ADB..."
"$ADB" wait-for-device

if [ "${1:-}" != "" ]; then
  echo "== Installing APK: $1"
  "$ADB" install -r "$1"
fi

PERM_MONITOR=$("$ADB" shell getprop persist.sys.permission.enable | tr -d '\r')
if [ "$PERM_MONITOR" = "true" ]; then
  echo "WARNING: persist.sys.permission.enable is 'true'."
  echo "On ColorOS 17, temporarily turn ON 'Disable system optimization' at the bottom of Developer options"
  echo "(switch language to English if hidden), re-run this script, then turn it back OFF afterwards."
fi

echo "== Granting READ_LOGS, WRITE_SECURE_SETTINGS, and overlay permission..."
"$ADB" shell pm grant "$PKG" android.permission.READ_LOGS
"$ADB" shell pm grant "$PKG" android.permission.WRITE_SECURE_SETTINGS
"$ADB" shell cmd appops set "$PKG" SYSTEM_ALERT_WINDOW allow || true

echo "== Enabling instant boot notification listener..."
"$ADB" shell cmd notification allow_listener "$PKG/$PKG.BootNotificationListener"

echo "== Setting Google/Gemini as default assistant, voice_interaction_service, and Autofill..."
"$ADB" shell settings --user 0 put secure assistant "$ASSISTANT"
"$ADB" shell settings --user 0 put secure voice_interaction_service "$ASSISTANT"
"$ADB" shell settings --user 0 put secure autofill_service "com.google.android.gms/com.google.android.gms.autofill.service.AutofillService" || true

echo "== Disabling 7-day ADB pairing authorization timeout..."
"$ADB" shell settings put global adb_allowed_connection_time 0

echo "== Whitelisting ColorGoogle and Google services from Doze..."
for p in "$PKG" com.google.android.googlequicksearchbox com.google.android.apps.bard com.google.android.gsf com.google.android.gms; do
  "$ADB" shell dumpsys deviceidle whitelist "+$p" >/dev/null 2>&1 || true
done

echo "== Disabling competing Breeno overlays & safe Chinese media/AI bloat (reversible with pm enable)..."
for p in com.heytap.speechassist com.coloros.colordirectservice \
         com.heytap.reader com.heytap.music com.coloros.video \
         com.oplus.aiwidgets com.oplus.aiwriter com.oplus.aipaint com.oplus.aipaper com.oplus.aicall; do
  "$ADB" shell pm disable-user --user 0 "$p" >/dev/null 2>&1 || true
done

echo "== Silencing ColorOS CN ad & recommendation flags..."
for k in key_recommend_service settings_personalize_recommendations qs_scene_recommendation_enable operation_manual_recommended_settings; do
  "$ADB" shell settings put secure "$k" 0 >/dev/null 2>&1 || true
done
for k in oplus_intelligent_recommend_show keyguard_apk_show_pictorial oplus_customize_cta_update_pictorial; do
  "$ADB" shell settings put system "$k" 0 >/dev/null 2>&1 || true
done

echo "== Starting ColorGoogle agent (if main switch is enabled)..."
"$ADB" shell sh /data/local/tmp/colorgoogle-activate.sh || true

echo
echo "Done! Next on your phone:"
echo "1. Turn OFF 'Disable system optimization' in Developer options."
echo "2. Keep 'USB debugging' ON (Wireless debugging can stay OFF)."
echo "3. Pair local wireless ADB once in ColorGoogle -> Home -> Reboot & recovery."
echo "4. Enable 'Auto launch' and 'Allow background activity' for ColorGoogle."
echo "5. Allow 'Lock screen cover' under App info -> Google Wallet -> Permissions for lock-screen Wallet."
