// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import android.os.Handler
import android.os.Looper
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.LemmaSessionRuntime

/** Applies the single preference store to an existing foreground session, never to a new runtime. */
internal class GeckoBrowserSettings(
    private val session: GeckoSession,
    private val preferences: BrowserPreferences,
    private val onFailure: () -> Unit,
) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val privateMode = session.settings.usePrivateMode
    private var closed = false
    private var syncingExceptions = false
    private var syncAgain = false
    private val observer = preferences.observe { key ->
        if (key in runtimeKeys || key === BrowserPreferences.HttpsOnlyExceptions) {
            if (Looper.myLooper() == Looper.getMainLooper()) changed(key)
            else main.post { changed(key) }
        }
    }

    init { apply() }

    private fun changed(key: BrowserPreferenceKey<*>) {
        if (closed) return
        if (key === BrowserPreferences.HttpsOnlyExceptions) syncHttpsExceptions() else apply()
    }

    /** Pop-ups acquire their runtime after their new-session handoff, so the host also calls this on load. */
    fun apply() {
        if (closed) return
        val runtime = LemmaSessionRuntime.forSession(session) ?: return
        val policy = BrowserRuntimePolicy.resolve(
            privateMode, preferences[BrowserPreferences.HttpsOnly],
            preferences[BrowserPreferences.TrackingProtection], preferences[BrowserPreferences.ThirdPartyCookies],
            preferences[BrowserPreferences.BackgroundPlay],
        )
        runCatching {
            runtime.settings.apply {
                allowInsecureConnections = if (policy.httpsOnly) GeckoRuntimeSettings.HTTPS_ONLY
                    else GeckoRuntimeSettings.HTTPS_ONLY_PRIVATE
                automaticFontSizeAdjustment = false
                fontSizeFactor = preferences[BrowserPreferences.TextSizePercent] / 100f
                forceUserScalableEnabled = preferences[BrowserPreferences.ForceEnableZoom]
                setGlobalPrivacyControl(preferences[BrowserPreferences.GlobalPrivacyControl])
                val languages = preferences[BrowserPreferences.ReadingLanguages]
                locales = languages.takeUnless { it.isEmpty() }?.toTypedArray()
                when (val dns = preferences[BrowserPreferences.SecureDns]) {
                    SecureDnsMode.Off -> {
                        setDohAutoselectEnabled(false)
                        setTrustedRecursiveResolverMode(GeckoRuntimeSettings.TRR_MODE_DISABLED)
                    }
                    SecureDnsMode.Automatic -> {
                        // Automatic uses Gecko's provider selection; explicit providers never silently fall back.
                        setTrustedRecursiveResolverUri("")
                        setDohAutoselectEnabled(true)
                        setTrustedRecursiveResolverMode(GeckoRuntimeSettings.TRR_MODE_FIRST)
                    }
                    is SecureDnsMode.Provider -> {
                        setDohAutoselectEnabled(false)
                        setTrustedRecursiveResolverUri(dns.endpoint)
                        setTrustedRecursiveResolverMode(GeckoRuntimeSettings.TRR_MODE_ONLY)
                    }
                }
                contentBlocking.apply {
                    setSafeBrowsing(if (preferences[BrowserPreferences.SafeBrowsing] == SafeBrowsingMode.STANDARD)
                        ContentBlocking.SafeBrowsing.DEFAULT else ContentBlocking.SafeBrowsing.NONE)
                    enhancedTrackingProtectionCategory = if (policy.strictTracking) ContentBlocking.EtpCategory.STRICT
                        else ContentBlocking.EtpCategory.STANDARD
                    enhancedTrackingProtectionLevel = ContentBlocking.EtpLevel.STRICT
                    strictSocialTrackingProtection = policy.strictTracking
                    setAntiTracking(
                        ContentBlocking.AntiTracking.DEFAULT or ContentBlocking.AntiTracking.STP or
                            ContentBlocking.AntiTracking.CRYPTOMINING or ContentBlocking.AntiTracking.FINGERPRINTING or
                            (if (policy.strictTracking) ContentBlocking.AntiTracking.EMAIL else 0),
                    )
                    cookieBehavior = if (policy.blockThirdPartyCookies) ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY
                        else ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS
                    // Personal and Strict Private have separate runtimes. Leave the unused
                    // Personal runtime's private baseline intact for its isolation contract.
                    if (privateMode) cookieBehaviorPrivateMode = ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY
                    cookiePurging = true
                    setBounceTrackingProtectionMode(if (policy.strictTracking)
                        ContentBlocking.BounceTrackingProtectionMode.BOUNCE_TRACKING_PROTECTION_MODE_ENABLED
                        else ContentBlocking.BounceTrackingProtectionMode.BOUNCE_TRACKING_PROTECTION_MODE_ENABLED_STANDBY)
                    setAllowListConvenienceTrackingProtection(!policy.strictTracking)
                }
            }
            session.settings.suspendMediaWhenInactive = policy.suspendBackgroundMedia
            GeckoCaptionSettings.apply(runtime, preferences[BrowserPreferences.ShowCaptions],
                preferences[BrowserPreferences.ReadingLanguages], privateMode, onFailure)
        }.onFailure { onFailure() }
        syncHttpsExceptions()
    }

    /**
     * Reconcile the real engine permissions, including stale entries after a process was interrupted.
     * The bridge filters to this foreground container and one permission type. Private never grants.
     */
    private fun syncHttpsExceptions() {
        if (closed || privateMode || LemmaSessionRuntime.forSession(session) == null) return
        if (syncingExceptions) { syncAgain = true; return }
        syncingExceptions = true
        LemmaSessionRuntime.getHttpsOnlyExceptions(session).accept({ stored ->
            if (!closed) {
                // Read after the async query: an older callback must not restore a revoked exception.
                val changes = httpsOnlyPermissionChanges(stored.orEmpty(), preferences[BrowserPreferences.HttpsOnlyExceptions])
                runCatching {
                    changes.remove.forEach {
                        LemmaSessionRuntime.setHttpsOnlyException(session, it, false)
                    }
                    changes.allow.forEach { LemmaSessionRuntime.setHttpsOnlyException(session, it, true) }
                }.onFailure { onFailure() }
            }
            finishedSync()
        }, {
            if (!closed) onFailure()
            finishedSync()
        })
    }

    private fun finishedSync() {
        syncingExceptions = false
        if (syncAgain) {
            syncAgain = false
            syncHttpsExceptions()
        }
    }

    override fun close() {
        closed = true
        observer.close()
        main.removeCallbacksAndMessages(null)
    }

    private companion object {
        val runtimeKeys = setOf(
            BrowserPreferences.HttpsOnly, BrowserPreferences.TrackingProtection, BrowserPreferences.ThirdPartyCookies,
            BrowserPreferences.SafeBrowsing, BrowserPreferences.GlobalPrivacyControl, BrowserPreferences.SecureDns,
            BrowserPreferences.TextSizePercent, BrowserPreferences.ForceEnableZoom, BrowserPreferences.ReadingLanguages,
            BrowserPreferences.BackgroundPlay,
            BrowserPreferences.ShowCaptions,
        )
    }
}
