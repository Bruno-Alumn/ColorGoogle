// SPDX-License-Identifier: GPL-3.0-only
package dev.evoker.homeholdcts;

import org.junit.Test;
import static org.junit.Assert.*;

public class DebugNagFilterTest {
    @Test public void cancelsPhoneManagerDebugAndAutoLaunchNags() {
        assertEquals(DebugNagFilter.Action.CANCEL, DebugNagFilter.classify(
                "com.coloros.phonemanager", 4004, false,
                "Turn off USB debugging", "Malware may abuse USB debugging..."));
        assertEquals(DebugNagFilter.Action.CANCEL, DebugNagFilter.classify(
                "com.coloros.phonemanager", 4003, false,
                "Disallow 4 auto-launch apps", "Extend battery life"));
        assertEquals(DebugNagFilter.Action.CANCEL, DebugNagFilter.classify(
                "com.coloros.phonemanager", 9999, false,
                "Turn off Developer options", "Tap to disable"));
        assertEquals(DebugNagFilter.Action.NONE, DebugNagFilter.classify(
                "com.coloros.phonemanager", 4112, false,
                "2 APKs not installed", "Tap to free up 244 MB."));
    }

    @Test public void snoozesOngoingSystemUiUsbDebugButKeepsUsbCharging() {
        assertEquals(DebugNagFilter.Action.SNOOZE, DebugNagFilter.classify(
                "com.android.systemui", 10004, true,
                "USB debugging enabled", "Disable USB debugging"));
        assertEquals(DebugNagFilter.Action.NONE, DebugNagFilter.classify(
                "com.android.systemui", 10005, true,
                "Charging this device via USB", "Tap for more options"));
    }

    @Test public void neverTouchesUserApps() {
        assertEquals(DebugNagFilter.Action.NONE, DebugNagFilter.classify(
                "com.whatsapp", 1, false,
                "Turn off USB debugging", "Just a chat message"));
        assertEquals(DebugNagFilter.Action.NONE, DebugNagFilter.classify(
                "com.google.android.gm", 2, false,
                "Developer options guide", "Email body"));
    }
}
