// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.content.Context
import android.os.Looper
import java.io.File
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings

/** Sole process owner. Closing a page only closes its session. */
internal object BrowserRuntime {
    private var runtime: GeckoRuntime? = null

    fun open(context: Context, profile: BrowserProfile, onTitle: (String) -> Unit): GeckoSession {
        requireUiThread()
        val engine = runtime ?: create(context.applicationContext).also { runtime = it }
        return GeckoSession(
            GeckoSessionSettings.Builder()
                .contextId(profile.id)
                .usePrivateMode(profile.isPrivate)
                .useTrackingProtection(profile.isPrivate)
                .build(),
        ).apply {
            contentDelegate = object : GeckoSession.ContentDelegate {
                override fun onTitleChange(session: GeckoSession, title: String?) {
                    title?.let(onTitle)
                }
            }
            open(engine)
        }
    }

    fun requireUiThread() {
        check(Looper.myLooper() == Looper.getMainLooper()) { "Browser sessions require the UI thread" }
    }

    private fun create(context: Context): GeckoRuntime {
        // This draft combines shared classifier defaults with private-mode controls.
        // The concurrent Mozilla Standard/Strict policy is blocked on the pinned runtime.
        val contentBlocking = ContentBlocking.Settings.Builder()
            .enhancedTrackingProtectionCategory(ContentBlocking.EtpCategory.STANDARD)
            .enhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.DEFAULT)
            .antiTracking(ContentBlocking.AntiTracking.STRICT)
            .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
            .cookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY)
            .emailTrackerBlockingPrivateMode(true)
            .queryParameterStrippingPrivateBrowsingEnabled(true)
            .build()
        // The pinned GeckoView reads this explicit, app-owned preferences file during create().
        // It contains no launch arguments or environment overrides.
        val config = File.createTempFile("browser-prefs-", ".yaml", context.noBackupFilesDir)
        try {
            config.writeText(STARTUP_PREFS)
            val settings = GeckoRuntimeSettings.Builder()
                .configFilePath(config.absolutePath)
                .contentBlocking(contentBlocking)
                .allowInsecureConnections(GeckoRuntimeSettings.HTTPS_ONLY_PRIVATE)
                .remoteDebuggingEnabled(false)
                .debugLogging(false)
                .consoleOutput(false)
                .aboutConfigEnabled(false)
                .build()
            return GeckoRuntime.create(context, settings).also { it.notifyTelemetryPrefChanged(false) }
        } finally {
            config.delete()
        }
    }

    private val STARTUP_PREFS = """
        prefs:
          dom.security.https_first: true
          dom.security.https_first_pbm: true
          privacy.trackingprotection.emailtracking.enabled: false
          privacy.fingerprintingProtection.pbmode: true
          datareporting.healthreport.uploadEnabled: false
          datareporting.policy.dataSubmissionEnabled: false
          toolkit.telemetry.enabled: false
          toolkit.telemetry.unified: false
          toolkit.telemetry.archive.enabled: false
    """.trimIndent()
}
