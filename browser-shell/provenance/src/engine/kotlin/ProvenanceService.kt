// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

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
import java.io.File
import java.net.InetAddress
import org.json.JSONObject
import org.lemma.browser.guard.AuditChannel
import org.lemma.browser.guard.NetworkGuard
import org.lemma.browser.guard.documentResult
import org.lemma.browser.lookups.ProvenanceProtocol
import org.lemma.browser.lookups.isPublicPeer
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings

/** The only runtime that can acquire a peer-checked document or consume an owner Lens upload. */
class ProvenanceService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val endpoint = Messenger(Handler(main.looper, ::receive))
    private var active: Operation? = null

    override fun onBind(intent: Intent): IBinder? = endpoint.binder.takeIf {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && intent.action == ProvenanceProtocol.ACTION &&
            Application.getProcessName() == "${packageName}:lemma_provenance" &&
            applicationInfo.processName != Application.getProcessName()
    }

    private fun receive(message: Message): Boolean {
        if (message.sendingUid != Process.myUid()) return true
        val caller = message.replyTo ?: return true
        when (message.what) {
            ProvenanceProtocol.START -> if (active == null) {
                val operation = Operation(caller)
                active = operation
                runCatching { operation.start(message.data) }.onFailure { operation.finish(null) }
            } else reply(caller, null)
            ProvenanceProtocol.CANCEL -> active?.takeIf { it.client.binder == caller.binder }?.finish(null)
        }
        return true
    }

    override fun onUnbind(intent: Intent): Boolean {
        active?.finish(null)
        return false
    }

    override fun onDestroy() {
        active?.finish(null)
        super.onDestroy()
    }

    private inner class Operation(val client: Messenger) {
        val current get() = active === this
        private val died = IBinder.DeathRecipient { main.post { finish(null) } }
        private val timeout = Runnable { finish(null) }
        private var guard: NetworkGuard? = null
        private var close: (() -> Unit)? = null

        @Suppress("UnsafeOptInUsageError")
        fun start(input: Bundle) {
            val kind = input.getString("kind")
            require(kind in setOf("image", "publisher", "upload"))
            val bytes = checkNotNull(input.getByteArray("peer"))
            require(isPublicPeer(bytes))
            val pin = checkNotNull(InetAddress.getByAddress(bytes).hostAddress)
            val audit = AuditChannel(checkNotNull(input.getBundle("audit")))
            client.binder.linkToDeath(died, 0)
            main.postDelayed(timeout, 24_000L)
            val engine = ProcessRuntime.runtime(applicationContext)
            ProcessRuntime.guard(applicationContext, engine, audit).accept({ installed ->
                if (current && installed != null) {
                    guard = installed
                    // Only one operation can own this process. Resolve its hostname to this numeric
                    // public address while TLS still authenticates the original DNS name.
                    GeckoPreferenceController.setGeckoPref("network.dns.forceResolve", pin,
                        GeckoPreferenceController.PREF_BRANCH_DEFAULT).accept({
                        if (current) runCatching {
                            if (kind == "upload") {
                                val operation = ProvenanceUploadOperation(engine, installed, audit, input, ::finish)
                                close = operation::close
                                operation.start()
                            } else {
                                val operation = ProvenancePeerRead(engine, installed, audit, input, kind == "image", ::finish)
                                close = operation::close
                                operation.start()
                            }
                        }.onFailure { finish(null) }
                    }, { finish(null) })
                }
            }, { finish(null) })
        }

        fun finish(value: JSONObject?) {
            if (!current) return
            active = null
            main.removeCallbacks(timeout)
            runCatching { client.binder.unlinkToDeath(died, 0) }
            runCatching { close?.invoke() }
            guard?.stop()?.accept({}, {})
            reply(client, value)
        }
    }

    private fun reply(caller: Messenger, value: JSONObject?) {
        val data = value?.let { runCatching { documentResult(it.toString()) }.getOrNull() }
        runCatching { caller.send(Message.obtain(null, if (data != null) ProvenanceProtocol.RESULT else 0).also {
            if (data != null) it.data = data
        }) }
    }

    private object ProcessRuntime {
        private var runtime: GeckoRuntime? = null
        private var guard: GeckoResult<NetworkGuard>? = null

        fun guard(app: Context, engine: GeckoRuntime, audit: AuditChannel): GeckoResult<NetworkGuard> =
            guard ?: NetworkGuard.install(app, engine, audit, "lemma-provenance-audit.sqlite").also { guard = it }

        fun runtime(app: Context): GeckoRuntime {
            runtime?.let { return it }
            val profile = File(app.noBackupFilesDir, "lemma-provenance-profile")
            check(profile.isDirectory || profile.mkdir())
            val prefs = File.createTempFile("provenance-", ".yaml", app.noBackupFilesDir)
            try {
                prefs.writeText("""
                    prefs:
                      network.proxy.type: 0
                      network.trr.mode: 5
                      network.dns.native_https_query: false
                      network.dns.use_https_rr_as_altsvc: false
                      network.http.altsvc.enabled: false
                      network.http.http3.enable: false
                      network.http.spdy.enabled.http2: false
                      network.http.speculative-parallel-limit: 0
                      network.dns.disablePrefetch: true
                      network.prefetch-next: false
                      network.predictor.enabled: false
                      network.cookie.cookieBehavior: 2
                      network.cookie.cookieBehavior.pbmode: 2
                      dom.serviceWorkers.enabled: false
                      datareporting.healthreport.uploadEnabled: false
                      toolkit.telemetry.enabled: false
                      toolkit.telemetry.unified: false
                """.trimIndent())
                val settings = GeckoRuntimeSettings.Builder().arguments(arrayOf("-profile", profile.absolutePath))
                    .configFilePath(prefs.absolutePath).contentBlocking(strictTrackingSettings())
                    .allowInsecureConnections(GeckoRuntimeSettings.HTTPS_ONLY)
                    .isolatedProcessEnabled(true).remoteDebuggingEnabled(false).aboutConfigEnabled(false).build()
                return GeckoRuntime.create(app, settings).also { it.notifyTelemetryPrefChanged(false); runtime = it }
            } finally {
                prefs.delete()
            }
        }
    }
}
