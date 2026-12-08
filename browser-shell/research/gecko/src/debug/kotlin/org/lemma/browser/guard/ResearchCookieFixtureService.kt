// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import android.app.Application
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.*
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.WebRequestError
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
            runCatching { start() }.onFailure { finish("startup-${it.javaClass.simpleName}") }
        }
        true
    })
    private var client: Messenger? = null
    private var runtime: GeckoRuntime? = null
    private var session: GeckoSession? = null
    private var privateMode = false
    private var stage = 0
    private var page: ResearchCookiePage? = null
    private val deadline = Runnable { finish("deadline") }
    private val pageDeadline = Runnable { finish("page-deadline") }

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
        val current = GeckoSession(GeckoSessionSettings.Builder().contextId("ai:public")
            .usePrivateMode(privateMode).useTrackingProtection(true).build())
        session = current
        current.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                if (session !== this@ResearchCookieFixtureService.session) return
                page?.title(title)
                advanceIfReady(current)
            }
            override fun onCrash(session: GeckoSession) {
                if (session === this@ResearchCookieFixtureService.session) finish("crash")
            }
            override fun onKill(session: GeckoSession) {
                if (session === this@ResearchCookieFixtureService.session) finish("killed")
            }
        }
        current.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(session: GeckoSession, url: String?,
                perms: List<GeckoSession.PermissionDelegate.ContentPermission>, hasUserGesture: Boolean) {
                if (session !== this@ResearchCookieFixtureService.session) return
                page?.location(url)
                advanceIfReady(current)
            }
            override fun onLoadError(session: GeckoSession, uri: String?, error: WebRequestError): GeckoResult<String>? {
                if (session === this@ResearchCookieFixtureService.session) finish("load-error-${error.category}-${error.code}")
                return null
            }
        }
        current.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                if (session === this@ResearchCookieFixtureService.session) page?.start(url)
            }
            override fun onPageStop(session: GeckoSession, success: Boolean) {
                if (session !== this@ResearchCookieFixtureService.session || page?.started != true) return
                if (!success) { finish("load-failed"); return }
                page?.stopped(true)
                advanceIfReady(current)
            }
        }
        current.open(checkNotNull(runtime))
        current.setActive(true)
        loadStage(current)
    }

    private fun loadStage(current: GeckoSession) {
        val path = if (stage == 1) "seed-personal" else "read"
        page = ResearchCookiePage(BASE + path, if (stage == 1) "B6:seeded-personal" else "B6:none")
        handler.removeCallbacks(pageDeadline)
        handler.postDelayed(pageDeadline, 15_000)
        current.loadUri(BASE + path)
    }

    private fun advanceIfReady(current: GeckoSession) {
        if (page?.takeReady() != true) return
        handler.removeCallbacks(pageDeadline)
        handler.post {
            if (current !== session || client == null) return@post
            if (stage < 2) { stage++; loadStage(current) } else {
                session = null
                current.close()
                if (privateMode) finish(null) else {
                    privateMode = true
                    openSession()
                }
            }
        }
    }

    private fun finish(failure: String?) {
        handler.removeCallbacks(deadline)
        handler.removeCallbacks(pageDeadline)
        val target = client ?: return
        client = null
        val opened = session
        session = null
        opened?.close()
        val reason = if (failure == null) "ok" else
            "$failure private=$privateMode stage=$stage ${page?.evidence().orEmpty()}"
        runCatching { target.send(Message.obtain(null, if (failure == null) 2 else 3).apply {
            data = Bundle().apply { putString("reason", reason) }
        }) }
    }

    override fun onUnbind(intent: Intent): Boolean {
        finish("unbound")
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
            if (message.sendingUid == Process.myUid()) {
                if (message.what == 2) result.complete(true) else result.completeExceptionally(
                    IllegalStateException(message.data.getString("reason").orEmpty()))
            }
            true
        })
        var bound = false
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                runCatching { Messenger(binder).send(Message.obtain(null, 1).apply { replyTo = reply }) }
                    .onFailure { result.completeExceptionally(it) }
            }
            override fun onServiceDisconnected(name: ComponentName) { result.completeExceptionally(IllegalStateException("Cookie probe binding unavailable")) }
            override fun onNullBinding(name: ComponentName) { result.completeExceptionally(IllegalStateException("Cookie probe binding unavailable")) }
            override fun onBindingDied(name: ComponentName) { result.completeExceptionally(IllegalStateException("Cookie probe binding unavailable")) }
        }
        result.whenComplete { _, _ -> main.post { if (bound) context.unbindService(connection) } }
        main.post {
            bound = context.bindService(Intent(context, ResearchCookieFixtureService::class.java), connection, Context.BIND_AUTO_CREATE)
            if (!bound) result.completeExceptionally(IllegalStateException("Cookie probe binding unavailable"))
        }
        return result
    }
}
