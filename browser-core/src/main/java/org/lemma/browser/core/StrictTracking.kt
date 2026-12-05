// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.ContentBlockingController
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession

internal fun strictTrackingSettings(): ContentBlocking.Settings = ContentBlocking.Settings.Builder()
    .enhancedTrackingProtectionCategory(ContentBlocking.EtpCategory.STRICT)
    .enhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.STRICT)
    .antiTracking(
        ContentBlocking.AntiTracking.DEFAULT or ContentBlocking.AntiTracking.STP or
            ContentBlocking.AntiTracking.CRYPTOMINING or ContentBlocking.AntiTracking.FINGERPRINTING or
            ContentBlocking.AntiTracking.EMAIL,
    )
    .strictSocialTrackingProtection(true)
    .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
    .cookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
    .cookiePurging(true)
    .bounceTrackingProtectionMode(
        ContentBlocking.BounceTrackingProtectionMode.BOUNCE_TRACKING_PROTECTION_MODE_ENABLED,
    )
    .allowListBaselineTrackingProtection(true)
    .allowListConvenienceTrackingProtection(false)
    .emailTrackerBlockingPrivateMode(true)
    .queryParameterStrippingPrivateBrowsingEnabled(true)
    .build()

internal fun GeckoRuntime.confirmSocialBlock(session: GeckoSession, origin: String, onResult: (Boolean) -> Unit) {
    contentBlockingController.getLog(session).accept({ entries ->
        onResult(entries.orEmpty().any { entry ->
            entry.origin == origin && entry.blockingData.any {
                it.blocked && it.category == ContentBlockingController.Event.BLOCKED_SOCIALTRACKING_CONTENT
            }
        })
    }, { onResult(false) })
}
