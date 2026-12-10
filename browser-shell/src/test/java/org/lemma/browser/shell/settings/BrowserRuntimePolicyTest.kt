// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserRuntimePolicyTest {
    @Test fun privateCannotInheritWeakerPersonalSettings() {
        val policy = BrowserRuntimePolicy.resolve(true, false, TrackingProtectionMode.STANDARD,
            ThirdPartyCookieMode.ALLOW, true)
        assertTrue(policy.httpsOnly)
        assertTrue(policy.strictTracking)
        assertTrue(policy.blockThirdPartyCookies)
        assertTrue(policy.suspendBackgroundMedia)
    }

    @Test fun personalChoicesReachTheEnginePolicy() {
        val relaxed = BrowserRuntimePolicy.resolve(false, false, TrackingProtectionMode.STANDARD,
            ThirdPartyCookieMode.ALLOW, true)
        assertFalse(relaxed.httpsOnly)
        assertFalse(relaxed.strictTracking)
        assertFalse(relaxed.blockThirdPartyCookies)
        assertFalse(relaxed.suspendBackgroundMedia)
        val strict = BrowserRuntimePolicy.resolve(false, true, TrackingProtectionMode.STRICT,
            ThirdPartyCookieMode.BLOCK, false)
        assertTrue(strict.httpsOnly)
        assertTrue(strict.strictTracking)
        assertTrue(strict.blockThirdPartyCookies)
        assertTrue(strict.suspendBackgroundMedia)
    }

    @Test fun retainedTabSuspendsMediaUntilUndoRestoresTheCurrentPreference() {
        val retained = BrowserRuntimePolicy.resolve(false, false, TrackingProtectionMode.STANDARD,
            ThirdPartyCookieMode.ALLOW, backgroundPlay = true, retainedForUndo = true)
        assertTrue(retained.suspendBackgroundMedia)
        val restored = BrowserRuntimePolicy.resolve(false, false, TrackingProtectionMode.STANDARD,
            ThirdPartyCookieMode.ALLOW, backgroundPlay = true, retainedForUndo = false)
        assertFalse(restored.suspendBackgroundMedia)
    }
}
