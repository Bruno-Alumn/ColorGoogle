// SPDX-License-Identifier: GPL-3.0-only
package dev.evoker.homeholdcts;

import org.junit.Test;
import static org.junit.Assert.*;

public class OemRedirectRouteTest {
    @Test public void redirectsHeytapBrowserUrlsAndMain() {
        OemRedirectRoute.Redirect r1 = OemRedirectRoute.classify(
                OemRedirectRoute.OEM_BROWSER, "android.intent.action.VIEW", "https://example.com/path");
        assertNotNull(r1);
        assertEquals(OemRedirectRoute.Kind.BROWSER, r1.kind);
        assertEquals("https://example.com/path", r1.uri);

        OemRedirectRoute.Redirect r2 = OemRedirectRoute.classify(
                OemRedirectRoute.OEM_BROWSER, "android.intent.action.MAIN", null);
        assertNotNull(r2);
        assertEquals(OemRedirectRoute.Kind.BROWSER, r2.kind);
        assertNull(r2.uri);

        assertNull(OemRedirectRoute.classify(
                OemRedirectRoute.OEM_BROWSER, "android.intent.action.VIEW", "content://internal/file"));
    }

    @Test public void redirectsHeytapMarketAndExtractsPackageId() {
        OemRedirectRoute.Redirect r1 = OemRedirectRoute.classify(
                OemRedirectRoute.OEM_MARKET, "android.intent.action.VIEW", "market://details?id=com.whatsapp");
        assertNotNull(r1);
        assertEquals(OemRedirectRoute.Kind.PLAY_STORE, r1.kind);
        assertEquals("market://details?id=com.whatsapp", r1.uri);

        OemRedirectRoute.Redirect r2 = OemRedirectRoute.classify(
                OemRedirectRoute.OEM_MARKET, "com.oppo.main.ACTION_LAUNCH", "oaps://mk/developer?pkg=com.discord&src=1");
        assertNotNull(r2);
        assertEquals(OemRedirectRoute.Kind.PLAY_STORE, r2.kind);
        assertEquals("market://details?id=com.discord", r2.uri);

        OemRedirectRoute.Redirect r3 = OemRedirectRoute.classify(
                OemRedirectRoute.OEM_MARKET, "android.intent.action.MAIN", null);
        assertNotNull(r3);
        assertEquals(OemRedirectRoute.Kind.PLAY_STORE, r3.kind);
        assertNull(r3.uri);
    }

    @Test public void ignoresUnrelatedPackagesAndDebounces() {
        assertNull(OemRedirectRoute.classify("org.mozilla.firefox", "android.intent.action.VIEW", "https://example.com"));
        assertNull(OemRedirectRoute.classify("com.android.vending", "android.intent.action.MAIN", null));

        OemRedirectRoute route = new OemRedirectRoute();
        assertFalse(route.accept(1000));
        route.configure(true);
        assertTrue(route.accept(1000));
        assertFalse(route.accept(1300));
        assertTrue(route.accept(1700));
        assertTrue(OemRedirectRoute.needsController(false, false, true));
    }
}
