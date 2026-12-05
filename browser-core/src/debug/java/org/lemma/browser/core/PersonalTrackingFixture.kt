// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import org.mozilla.geckoview.ExperimentalGeckoViewApi
import org.mozilla.geckoview.GeckoPreferenceController

/** Checks Gecko's effective policy preferences after the sample starts its personal runtime. */
internal object PersonalTrackingFixture {
    // Keep the expected Gecko preferences independent of the content-blocking builder.
    private val expected = mapOf<String, Any>(
        "browser.contentblocking.category" to "standard",
        "privacy.trackingprotection.annotate_channels" to true,
        "privacy.annotate_channels.strict_list.enabled" to true,
        "urlclassifier.trackingTable" to
            "moztest-track-simple,ads-track-digest256,analytics-track-digest256,social-track-digest256",
        "privacy.trackingprotection.cryptomining.enabled" to true,
        "privacy.trackingprotection.fingerprinting.enabled" to true,
        "privacy.trackingprotection.emailtracking.enabled" to false,
        "privacy.socialtracking.block_cookies.enabled" to true,
        "urlclassifier.features.socialtracking.annotate.blacklistTables" to
            "social-tracking-protection-facebook-digest256,social-tracking-protection-linkedin-digest256," +
            "social-tracking-protection-twitter-digest256",
        "privacy.trackingprotection.socialtracking.enabled" to false,
        "network.cookie.cookieBehavior" to 5,
        "network.cookie.cookieBehavior.pbmode" to 5,
        "privacy.purge_trackers.enabled" to true,
        "privacy.bounceTrackingProtection.mode" to 2,
        "privacy.trackingprotection.allow_list.baseline.enabled" to true,
        "privacy.trackingprotection.allow_list.convenience.enabled" to true,
    )

    @JvmStatic
    @ExperimentalGeckoViewApi
    fun checkConfiguredPreferences(onComplete: (String?) -> Unit) {
        GeckoPreferenceController.getGeckoPrefs(expected.keys.toList()).accept({ prefs ->
            val actual = prefs.orEmpty().associate { it.pref to it.value }
            val mismatches = expected.entries.filter { (name, value) -> actual[name] != value }
            onComplete(mismatches.takeIf { it.isNotEmpty() }?.joinToString { (name, value) ->
                "$name expected $value, got ${actual[name]}"
            })
        }, { error -> onComplete("Could not read Gecko tracking preferences (${error?.javaClass?.simpleName})") })
    }
}
