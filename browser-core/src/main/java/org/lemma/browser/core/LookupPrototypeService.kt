// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.app.Application
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.RemoteException
import java.io.File
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings

/** The debug-only manifest places this owner in the dedicated process. */
class LookupPrototypeService : Service() {
    private val sessions = mutableMapOf<IBinder, GeckoSession>()
    private var runtime: GeckoRuntime? = null
    private var stopping = false
    private val handler = Handler(Looper.getMainLooper(), ::receive)
    private val endpoint = Messenger(handler)

    override fun onBind(intent: Intent): IBinder? =
        endpoint.binder.takeIf {
            ownsProcess() && LookupPrototypeProtocol.available(this) &&
                intent.action == LookupPrototypeProtocol.ACTION && !stopping
        }

    private fun receive(message: Message): Boolean {
        if (stopping || message.sendingUid != Process.myUid()) return true
        val client = message.replyTo ?: return true
        when (message.what) {
            LookupPrototypeProtocol.OPEN -> open(client, message.data)
            LookupPrototypeProtocol.FOLLOW ->
                sessions[client.binder]?.loadUri(LookupPrototypeProtocol.CONTROL_TARGET)
            LookupPrototypeProtocol.CLOSE -> sessions.remove(client.binder)?.close()
        }
        return true
    }

    private fun open(client: Messenger, args: Bundle) {
        if (client.binder in sessions || sessions.size >= 6) return
        val id = args.getString(LookupPrototypeProtocol.PROFILE_ID) ?: return
        val profile = try {
            BrowserProfile.lookup(id)
        } catch (_: IllegalArgumentException) {
            return
        }
        val document = args.getString(LookupPrototypeProtocol.DOCUMENT) ?: return
        if (document !in LookupPrototypeProtocol.documents) return

        val engine = runtime ?: createRuntime().also { runtime = it }
        val session = GeckoSession(
            GeckoSessionSettings.Builder()
                .contextId(profile.id)
                .usePrivateMode(true)
                .useTrackingProtection(true)
                .build(),
        )
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny> =
                if (request.uri in LookupPrototypeProtocol.documents ||
                    request.uri == LookupPrototypeProtocol.CONTROL_TARGET
                ) GeckoResult.allow() else GeckoResult.deny()
        }
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                if (sessions[client.binder] !== session || title !in LookupPrototypeProtocol.markers) return
                try {
                    client.send(Message.obtain(null, LookupPrototypeProtocol.TITLE).apply {
                        data = Bundle().apply { putString(LookupPrototypeProtocol.MARKER, title) }
                    })
                } catch (_: RemoteException) {
                    sessions.remove(client.binder)?.close()
                }
            }
        }
        session.open(engine)
        sessions[client.binder] = session
        session.setActive(true)
        session.loadUri(document)
    }

    override fun onUnbind(intent: Intent): Boolean {
        shutDown()
        return false
    }

    override fun onDestroy() {
        shutDown()
        super.onDestroy()
    }

    private fun shutDown() {
        if (stopping || !ownsProcess()) return
        stopping = true
        sessions.values.forEach { it.close() }
        sessions.clear()
        // GeckoRuntime is not restartable within a process. Only this dedicated PID ends.
        val engine = runtime
        if (engine == null) {
            Process.killProcess(Process.myPid())
        } else {
            handler.postDelayed({ Process.killProcess(Process.myPid()) }, 5_000)
            engine.shutdown()
        }
    }

    private fun ownsProcess(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            Application.getProcessName() == packageName + LookupPrototypeProtocol.PROCESS

    private fun createRuntime(): GeckoRuntime {
        check(ownsProcess()) { "Lookup runtime requires its dedicated process" }
        val profile = File(noBackupFilesDir, "lemma-b6-lookup")
        check(profile.isDirectory || profile.mkdir()) { "Could not create lookup profile" }
        val config = File.createTempFile("lookup-prefs-", ".yaml", noBackupFilesDir)
        try {
            config.writeText(LOOKUP_PREFS)
            val strict = ContentBlocking.Settings.Builder()
                .enhancedTrackingProtectionCategory(ContentBlocking.EtpCategory.STRICT)
                .enhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.STRICT)
                .antiTracking(STRICT_CATEGORIES)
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
            val settings = GeckoRuntimeSettings.Builder()
                .arguments(arrayOf("-profile", profile.absolutePath))
                .configFilePath(config.absolutePath)
                .contentBlocking(strict)
                .isolatedProcessEnabled(true)
                .allowInsecureConnections(GeckoRuntimeSettings.HTTPS_ONLY)
                .remoteDebuggingEnabled(false)
                .debugLogging(false)
                .consoleOutput(false)
                .aboutConfigEnabled(false)
                .build()
            return GeckoRuntime.create(applicationContext, settings).also {
                it.delegate = GeckoRuntime.Delegate { Process.killProcess(Process.myPid()) }
                it.notifyTelemetryPrefChanged(false)
            }
        } finally {
            config.delete()
        }
    }

    private companion object {
        // The pinned Android Components Strict policy includes the Mozilla social list.
        val STRICT_CATEGORIES = ContentBlocking.AntiTracking.DEFAULT or ContentBlocking.AntiTracking.STP or
            ContentBlocking.AntiTracking.CRYPTOMINING or ContentBlocking.AntiTracking.FINGERPRINTING or
            ContentBlocking.AntiTracking.EMAIL

        val LOOKUP_PREFS = """
            prefs:
              urlclassifier.features.socialtracking.blacklistHosts: localhost
              privacy.fingerprintingProtection.pbmode: true
              datareporting.healthreport.uploadEnabled: false
              datareporting.policy.dataSubmissionEnabled: false
              toolkit.telemetry.enabled: false
              toolkit.telemetry.unified: false
              toolkit.telemetry.archive.enabled: false
        """.trimIndent()
    }
}
