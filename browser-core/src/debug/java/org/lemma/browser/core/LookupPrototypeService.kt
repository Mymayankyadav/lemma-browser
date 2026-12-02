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
import org.mozilla.geckoview.ContentBlockingController
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings

/** The debug-only manifest places this owner in the dedicated process. */
class LookupPrototypeService internal constructor(
    private val startFixture: ((GeckoSession, String) -> Unit)?,
) : Service() {
    constructor() : this(null)

    private class Tab(val session: GeckoSession) {
        var confirmed = false
    }

    private val tabs = mutableMapOf<IBinder, Tab>()
    private var runtime: GeckoRuntime? = null
    private var stopping = false
    private val handler = Handler(Looper.getMainLooper(), ::receive)
    private val endpoint = Messenger(handler)
    internal val messageEndpoint: IBinder get() = endpoint.binder

    override fun onBind(intent: Intent): IBinder? =
        messageEndpoint.takeIf {
            ownsProcess() && LookupPrototypeProtocol.available(this) &&
                intent.action == LookupPrototypeProtocol.ACTION && !stopping
        }

    private fun receive(message: Message): Boolean {
        if (stopping || message.sendingUid != Process.myUid()) return true
        val client = message.replyTo ?: return true
        when (message.what) {
            LookupPrototypeProtocol.OPEN -> open(client, message.data)
            LookupPrototypeProtocol.FOLLOW -> follow(client)
            LookupPrototypeProtocol.CLOSE -> closeTab(client)
        }
        return true
    }

    private fun open(client: Messenger, args: Bundle) {
        if (client.binder in tabs) {
            reply(client, LookupPrototypeProtocol.OPEN_REJECTED)
            return
        }
        if (tabs.size >= 6) {
            reply(client, LookupPrototypeProtocol.AT_CAPACITY)
            return
        }
        val id = args.getString(LookupPrototypeProtocol.PROFILE_ID).orEmpty()
        val profile = try {
            BrowserProfile.lookup(id)
        } catch (_: IllegalArgumentException) {
            reply(client, LookupPrototypeProtocol.OPEN_REJECTED)
            return
        }
        val document = args.getString(LookupPrototypeProtocol.DOCUMENT)
        if (document == null || document !in LookupPrototypeProtocol.documents) {
            reply(client, LookupPrototypeProtocol.OPEN_REJECTED)
            return
        }

        try {
            openTab(client, profile, document)
        } catch (_: Exception) {
            closeTab(client)
            reply(client, LookupPrototypeProtocol.OPEN_REJECTED)
        }
    }

    private fun openTab(client: Messenger, profile: BrowserProfile, document: String) {
        val session = GeckoSession(
            GeckoSessionSettings.Builder()
                .contextId(profile.id)
                .usePrivateMode(true)
                .useTrackingProtection(true)
                .build(),
        )
        val tab = Tab(session)
        tabs[client.binder] = tab
        if (document == LookupPrototypeProtocol.SOCIAL_DOCUMENT) {
            // Gecko enables the module that answers getLog only when a delegate is installed.
            session.contentBlockingDelegate = object : ContentBlocking.Delegate {}
        }
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny> =
                if (request.uri in LookupPrototypeProtocol.documents ||
                    request.uri == LookupPrototypeProtocol.CONTROL_TARGET
                ) GeckoResult.allow() else GeckoResult.deny()
        }
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                if (tab.confirmed || tabs[client.binder] !== tab || url != document) return
                tab.confirmed = true
                if (!reply(client, LookupPrototypeProtocol.OPENED)) closeTab(client)
            }
        }
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onCrash(session: GeckoSession) = retireTab(client, tab)

            override fun onKill(session: GeckoSession) = retireTab(client, tab)

            override fun onTitleChange(session: GeckoSession, title: String?) {
                if (!tab.confirmed || tabs[client.binder] !== tab || title !in LookupPrototypeProtocol.pageMarkers) return
                if (document == LookupPrototypeProtocol.SOCIAL_DOCUMENT && title == "B6:social-blocked") {
                    val engine = runtime ?: return
                    engine.contentBlockingController.getLog(session).accept({ entries ->
                        val blockedByGecko = entries.orEmpty().any { entry ->
                            entry.origin == LookupPrototypeProtocol.SOCIAL_ORIGIN && entry.blockingData.any {
                                it.blocked && it.category == ContentBlockingController.Event.BLOCKED_SOCIALTRACKING_CONTENT
                            }
                        }
                        val marker = if (blockedByGecko) LookupPrototypeProtocol.SOCIAL_CONFIRMED
                        else LookupPrototypeProtocol.SOCIAL_UNCONFIRMED
                        reportTitle(client, tab, marker)
                    }, {
                        reportTitle(client, tab, LookupPrototypeProtocol.SOCIAL_UNCONFIRMED)
                    })
                } else {
                    reportTitle(client, tab, title)
                }
            }
        }
        if (startFixture != null) {
            startFixture.invoke(session, document)
            return
        }
        val engine = runtime ?: createRuntime().also { runtime = it }
        session.open(engine)
        session.setActive(true)
        session.loadUri(document)
    }

    private fun follow(client: Messenger) {
        val tab = tabs[client.binder] ?: return
        if (!tab.confirmed) return
        if (!tab.session.isOpen) {
            retireTab(client, tab)
            return
        }
        tab.session.loadUri(LookupPrototypeProtocol.CONTROL_TARGET)
    }

    private fun retireTab(client: Messenger, tab: Tab) {
        if (tabs[client.binder] !== tab) return
        closeTab(client)
        reply(client, LookupPrototypeProtocol.TAB_RETIRED)
    }

    private fun reportTitle(client: Messenger, tab: Tab, title: String?) {
        if (tabs[client.binder] !== tab) return
        val data = Bundle().apply { putString(LookupPrototypeProtocol.MARKER, title) }
        if (!reply(client, LookupPrototypeProtocol.TITLE, data)) closeTab(client)
    }

    private fun reply(client: Messenger, what: Int, data: Bundle? = null): Boolean = try {
        client.send(Message.obtain(null, what).apply { if (data != null) setData(data) })
        true
    } catch (_: RemoteException) {
        false
    }

    private fun closeTab(client: Messenger) {
        tabs.remove(client.binder)?.session?.let { if (it.isOpen) it.close() }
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
        val sessions = tabs.values.map { it.session }
        tabs.clear()
        sessions.forEach { if (it.isOpen) it.close() }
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
