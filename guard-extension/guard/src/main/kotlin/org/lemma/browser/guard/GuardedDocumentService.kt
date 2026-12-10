// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import android.app.Application
import android.app.Service
import android.content.Context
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
import org.json.JSONObject
import org.lemma.browser.core.BrowserProfile
import org.lemma.browser.core.strictTrackingSettings
import org.lemma.browser.lookups.MAX_RECIPE_RESULT_CHARS
import org.lemma.browser.lookups.isDedicatedRecipeProcess
import org.lemma.browser.lookups.isRecipeDocumentUrl
import org.mozilla.gecko.util.GeckoBundle
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebExtension

/** The browser-core manifest registers this service in the dedicated recipe process. */
class GuardedDocumentService : Service() {
    private val endpoint = Messenger(Handler(Looper.getMainLooper(), ::receive))
    private var owned: DocumentLoad? = null

    override fun onBind(intent: Intent): IBinder? = endpoint.binder.takeIf {
        intent.action == DocumentProtocol.ACTION && ownsRecipeProcess() && !DocumentProcess.startupFailed
    }

    private fun receive(message: Message): Boolean {
        if (message.sendingUid != Process.myUid()) return true
        val client = message.replyTo ?: return true
        when (message.what) {
            DocumentProtocol.READ -> start(client, message.data)
            DocumentProtocol.CANCEL -> owned?.takeIf { it.client.binder == client.binder }?.cancel()
        }
        return true
    }

    private fun start(client: Messenger, data: Bundle) {
        if (DocumentProcess.active != null) {
            client.reply(DocumentProtocol.FAILED)
            return
        }
        try {
            val profile = BrowserProfile.lookup(data.getString("profile").orEmpty())
            val uri = data.getString("document").orEmpty()
            require(isRecipeDocumentUrl(uri))
            val extraction = data.getString("extraction").orEmpty()
            require(extraction.length in 2..4096)
            val config = JSONObject(extraction).put("type", "read")
            val sink = AuditChannel(checkNotNull(data.getBundle("audit")))
            val redirect = data.getString("redirectRoute")?.let { route ->
                DocumentRedirect(route, checkNotNull(data.getBinder("redirectRule")))
            }
            val omitCookies = data.getBoolean("omitCookies")
            owned = DocumentLoad(client, profile.id, uri, config, sink, redirect, omitCookies).also { load ->
                DocumentProcess.active = load
                load.start(applicationContext)
            }
        } catch (_: Exception) {
            DocumentProcess.active?.takeIf { it.client.binder == client.binder }?.cancel()
            client.reply(DocumentProtocol.FAILED)
        }
    }

    override fun onUnbind(intent: Intent): Boolean {
        owned?.cancel()
        owned = null
        if (ownsRecipeProcess() && DocumentProcess.startupFailed) Process.killProcess(Process.myPid())
        return false
    }

    override fun onDestroy() {
        owned?.cancel()
        super.onDestroy()
        if (ownsRecipeProcess() && DocumentProcess.startupFailed) Process.killProcess(Process.myPid())
    }
}

private fun Context.ownsRecipeProcess() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
    isDedicatedRecipeProcess(packageName, applicationInfo.processName, Application.getProcessName())

private object DocumentProcess {
    var active: DocumentLoad? = null
    var startupFailed = false
    private var runtime: GeckoRuntime? = null
    private var owner: GeckoResult<NetworkGuard>? = null

    fun runtime(context: Context): GeckoRuntime = runtime ?: createRuntime(context).also { runtime = it }

    fun guard(context: Context, sink: AuditChannel): GeckoResult<NetworkGuard> =
        owner ?: NetworkGuard.install(context, runtime(context), sink, "lemma-recipe-audit.sqlite").also { owner = it }

    private fun createRuntime(context: Context): GeckoRuntime {
        val profile = File(context.noBackupFilesDir, "lemma-recipe-profile")
        check(profile.isDirectory || profile.mkdir()) { "Could not create the recipe profile" }
        val prefs = File.createTempFile("recipe-prefs-", ".yaml", context.noBackupFilesDir)
        try {
            prefs.writeText(PREFS)
            val settings = GeckoRuntimeSettings.Builder()
                .arguments(arrayOf("-profile", profile.absolutePath))
                .configFilePath(prefs.absolutePath)
                .contentBlocking(strictTrackingSettings())
                .allowInsecureConnections(GeckoRuntimeSettings.HTTPS_ONLY)
                .isolatedProcessEnabled(true)
                .remoteDebuggingEnabled(false)
                .aboutConfigEnabled(false)
                .build()
            return GeckoRuntime.create(context, settings).also { it.notifyTelemetryPrefChanged(false) }
        } finally {
            prefs.delete()
        }
    }

    private val PREFS = """
        prefs:
          network.prefetch-next: false
          network.dns.disablePrefetch: true
          network.predictor.enabled: false
          network.http.speculative-parallel-limit: 0
          dom.serviceWorkers.enabled: false
          datareporting.healthreport.uploadEnabled: false
          toolkit.telemetry.enabled: false
          toolkit.telemetry.unified: false
          toolkit.telemetry.archive.enabled: false
    """.trimIndent()
}

private class DocumentLoad(
    val client: Messenger,
    private val profile: String,
    private val uri: String,
    private val config: JSONObject,
    private val auditSink: AuditChannel,
    private val redirect: DocumentRedirect?,
    private val omitCookies: Boolean,
) : WebExtension.MessageDelegate {
    private val handler = Handler(Looper.getMainLooper())
    private val deadline = Runnable(::failed)
    private var guard: NetworkGuard? = null
    private var session: GeckoSession? = null
    private var audited = false
    private var ready = false
    private var output: String? = null
    private val active: Boolean get() = DocumentProcess.active === this
    private val clientDied = IBinder.DeathRecipient { handler.post(::cancel) }

    fun start(context: Context) {
        client.binder.linkToDeath(clientDied, 0)
        handler.postDelayed(deadline, 24_000L)
        try {
            DocumentProcess.guard(context, auditSink).accept({ installed ->
                if (active && installed != null) prepare(installed, DocumentProcess.runtime(context))
            }, { startupFailed(context) })
        } catch (_: RuntimeException) {
            startupFailed(context)
        }
    }

    private fun startupFailed(context: Context) {
        DocumentProcess.startupFailed = true
        if (active) failed()
        else if (DocumentProcess.active == null && context.ownsRecipeProcess()) Process.killProcess(Process.myPid())
    }

    private fun prepare(installed: NetworkGuard, engine: GeckoRuntime) {
        guard = installed
        val audit = GeckoResult<Unit>()
        audit.accept({
            audited = true
            deliver()
        }, { failed() })
        installed.document(uri, audit, auditSink, redirect, omitCookies).accept({
            if (active) {
                try {
                    open(installed, engine)
                } catch (_: Exception) {
                    failed()
                }
            }
        }, { failed() })
    }

    private fun open(installed: NetworkGuard, engine: GeckoRuntime) {
        installed.watchSession(::failed)
        val tab = GeckoSession(GeckoSessionSettings.Builder()
            .contextId(profile).usePrivateMode(true).useTrackingProtection(true).build())
        session = tab
        tab.webExtensionController.setMessageDelegate(installed.extension, this, READER_APP)
        tab.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest):
                GeckoResult<AllowOrDeny> =
                when {
                    active && request.isRedirect && redirect?.matches(request.uri) == true -> GeckoResult.allow()
                    active && !request.isRedirect && request.isDirectNavigation && request.uri == uri -> GeckoResult.allow()
                    else -> installed.denyNavigation(auditSink, "lookup-navigation")
                }

            override fun onSubframeLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest):
                GeckoResult<AllowOrDeny> = installed.denyNavigation(auditSink, "lookup-subframe")
        }
        tab.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStop(session: GeckoSession, success: Boolean) {
                if (!success) failed()
            }
        }
        tab.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onCrash(session: GeckoSession) = failed()
            override fun onKill(session: GeckoSession) = failed()
        }
        tab.open(engine)
        tab.setActive(true)
        tab.load(GeckoSession.Loader().uri(uri).flags(GeckoSession.LOAD_FLAGS_BYPASS_CACHE))
    }

    override fun onMessage(nativeApp: String, raw: Any, sender: WebExtension.MessageSender): GeckoResult<Any>? {
        if (!active || nativeApp != READER_APP || raw !is JSONObject ||
            sender.webExtension.id != guard?.extension?.id || sender.session !== session ||
            !sender.isTopLevel || sender.url != (redirect?.releasedDocument ?: uri) ||
            sender.environmentType != WebExtension.MessageSender.ENV_TYPE_CONTENT_SCRIPT
        ) return null
        when (raw.opt("type")) {
            "ready" -> if (!ready) {
                ready = true
                return GeckoResult.fromValue(GeckoBundle.fromJSONObject(config))
            }
            "failed" -> failed()
            "result" -> if (ready && output == null) {
                val data = raw.toString()
                if (data.length > MAX_RECIPE_RESULT_CHARS) failed() else {
                    output = data
                    deliver()
                }
            }
        }
        return null
    }

    private fun deliver() {
        val data = output ?: return
        if (!active || !audited) return
        cancel()
        client.reply(DocumentProtocol.RESULT, documentResult(data))
    }

    private fun failed() {
        if (!active) return
        cancel()
        client.reply(DocumentProtocol.FAILED)
    }

    fun cancel() {
        if (!active) return
        DocumentProcess.active = null
        handler.removeCallbacks(deadline)
        try {
            client.binder.unlinkToDeath(clientDied, 0)
        } catch (_: NoSuchElementException) {
            // Binding ended before the death recipient was registered.
        }
        guard?.stop()?.accept({}, {})
        val opened = session
        session = null
        if (opened?.isOpen == true) opened.close()
    }

    private companion object {
        const val READER_APP = "lemma_reader"
    }
}

private fun Messenger.reply(what: Int, data: Bundle? = null): Boolean = try {
    send(Message.obtain(null, what).apply { if (data != null) setData(data) })
    true
} catch (_: RemoteException) {
    false
}
