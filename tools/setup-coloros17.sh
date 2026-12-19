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

echo "== Setting Google/Gemini as default assistant and voice_interaction_service..."
"$ADB" shell settings --user 0 put secure assistant "$ASSISTANT"
"$ADB" shell settings --user 0 put secure voice_interaction_service "$ASSISTANT"

echo "== Disabling 7-day ADB pairing authorization timeout..."
"$ADB" shell settings put global adb_allowed_connection_time 0

echo "== Whitelisting ColorGoogle and Google services from Doze..."
for p in "$PKG" com.google.android.googlequicksearchbox com.google.android.apps.bard com.google.android.gsf com.google.android.gms; do
  "$ADB" shell dumpsys deviceidle whitelist "+$p" >/dev/null 2>&1 || true
done

echo "== Disabling competing Breeno overlays for user 0 (reversible with pm enable)..."
"$ADB" shell pm disable-user --user 0 com.heytap.speechassist || true
"$ADB" shell pm disable-user --user 0 com.coloros.colordirectservice || true

echo "== Starting ColorGoogle agent (if main switch is enabled)..."
"$ADB" shell sh /data/local/tmp/colorgoogle-activate.sh || true

echo
echo "Done! Next on your phone:"
echo "1. Turn OFF 'Disable system optimization' in Developer options."
echo "2. Keep 'USB debugging' ON (Wireless debugging can stay OFF)."
echo "3. Pair local wireless ADB once in ColorGoogle -> Beta -> Wireless ADB recovery."
echo "4. Enable 'Auto launch' and 'Allow background activity' for ColorGoogle."
