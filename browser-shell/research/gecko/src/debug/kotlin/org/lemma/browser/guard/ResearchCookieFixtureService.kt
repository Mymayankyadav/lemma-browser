// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import android.app.Application
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.*
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import java.io.File
import java.util.concurrent.CompletableFuture

/** Debug-only regression probe. Production research retains HTTPS-only single-document reads. */
class ResearchCookieFixtureService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val endpoint = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.sendingUid == Process.myUid() && message.what == 1 && client == null) {
            client = message.replyTo
            runCatching { start() }.onFailure { finish(false) }
        }
        true
    })
    private var client: Messenger? = null
    private var runtime: GeckoRuntime? = null
    private var session: GeckoSession? = null
    private var privateMode = false
    private var stage = 0
    private var title = ""
    private val deadline = Runnable { finish(false) }

    override fun onBind(intent: Intent): IBinder? = endpoint.binder.takeIf {
        Build.VERSION.SDK_INT >= 29 && Application.getProcessName() == "$packageName:lemma_research_cookie_fixture"
    }

    private fun start() {
        handler.postDelayed(deadline, 60_000)
        val profile = File(noBackupFilesDir, "b38-cookie-fixture").apply { mkdirs() }
        runtime = GeckoRuntime.create(this, GeckoRuntimeSettings.Builder()
            .arguments(arrayOf("-profile", profile.absolutePath))
            .contentBlocking(researchContentBlockingSettings())
            .allowInsecureConnections(GeckoRuntimeSettings.ALLOW_ALL)
            .remoteDebuggingEnabled(false).aboutConfigEnabled(false).build())
        openSession()
    }

    private fun openSession() {
        stage = 0
        title = ""
        val current = GeckoSession(GeckoSessionSettings.Builder().contextId("ai:public")
            .usePrivateMode(privateMode).useTrackingProtection(true).build())
        session = current
        current.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, value: String?) { title = value.orEmpty() }
            override fun onCrash(session: GeckoSession) = finish(false)
        }
        current.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStop(session: GeckoSession, success: Boolean) {
                if (session !== this@ResearchCookieFixtureService.session) return
                if (!success || title != when (stage) { 1 -> "B6:seeded-personal"; else -> "B6:none" }) {
                    finish(false)
                    return
                }
                handler.post {
                    when (stage++) {
                        0 -> current.loadUri(BASE + "seed-personal")
                        1 -> current.loadUri(BASE + "read")
                        else -> {
                            this@ResearchCookieFixtureService.session = null
                            current.close()
                            if (privateMode) finish(true) else {
                                privateMode = true
                                openSession()
                            }
                        }
                    }
                }
            }
        }
        current.open(checkNotNull(runtime))
        current.setActive(true)
        // Read before seed: a personal profile cookie must never appear in ai:public.
        current.loadUri(BASE + "read")
    }

    private fun finish(success: Boolean) {
        handler.removeCallbacks(deadline)
        val target = client ?: return
        client = null
        session?.close()
        session = null
        runCatching { target.send(Message.obtain(null, if (success) 2 else 3)) }
    }

    override fun onUnbind(intent: Intent): Boolean {
        finish(false)
        runtime?.shutdown()
        if (Build.VERSION.SDK_INT >= 29 && Application.getProcessName() == "$packageName:lemma_research_cookie_fixture") {
            Process.killProcess(Process.myPid())
        }
        return false
    }

    private companion object { const val BASE = "http://127.0.0.1:8765/b6/" }
}

/** Bind from instrumentation while the fixture's personal cookie session remains open. */
object ResearchCookieFixture {
    @JvmStatic fun check(context: Context): CompletableFuture<Boolean> {
        val result = CompletableFuture<Boolean>()
        val main = Handler(Looper.getMainLooper())
        val reply = Messenger(Handler(Looper.getMainLooper()) { message ->
            if (message.sendingUid == Process.myUid()) result.complete(message.what == 2)
            true
        })
        var bound = false
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                runCatching { Messenger(binder).send(Message.obtain(null, 1).apply { replyTo = reply }) }
                    .onFailure { result.completeExceptionally(it) }
            }
            override fun onServiceDisconnected(name: ComponentName) { result.complete(false) }
            override fun onNullBinding(name: ComponentName) { result.complete(false) }
            override fun onBindingDied(name: ComponentName) { result.complete(false) }
        }
        result.whenComplete { _, _ -> main.post { if (bound) context.unbindService(connection) } }
        main.post {
            bound = context.bindService(Intent(context, ResearchCookieFixtureService::class.java), connection, Context.BIND_AUTO_CREATE)
            if (!bound) result.complete(false)
        }
        return result
    }
}
