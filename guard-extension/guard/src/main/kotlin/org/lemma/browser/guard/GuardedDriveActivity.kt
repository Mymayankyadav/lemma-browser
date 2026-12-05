// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Messenger
import android.os.Process
import android.view.MotionEvent
import android.view.WindowManager
import java.io.File
import org.json.JSONObject
import org.lemma.browser.core.strictTrackingSettings
import org.lemma.browser.rules.Decision
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings

/** The non-exported window and runtime in the dedicated Drive process. */
class GuardedDriveActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val timeout = Runnable { finishDrive(DriveExit.UNAVAILABLE) }
    private val ownerDied = IBinder.DeathRecipient { main.post { finishDrive(DriveExit.STOPPED) } }
    private val stop = Messenger(Handler(main.looper) { message ->
        if (message.what == DriveLaunch.STOP && message.sendingUid == Process.myUid()) finishDrive(DriveExit.STOPPED)
        true
    })
    private var owner: IBinder? = null
    private var exit: Messenger? = null
    private var payload: Bundle? = null
    private var configuredGuard: NetworkGuard? = null
    private var page: GuardedDrivePage? = null
    private var started = false
    private var ended = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val data = intent.getBundleExtra(DriveLaunch.EXTRA)
        exit = data?.getBinder("exit")?.let(::Messenger)
        if (!ownsDriveProcess() || state != null || data == null || DriveProcess.active != null) {
            finishDrive(DriveExit.UNAVAILABLE)
            return
        }
        DriveProcess.active = this
        payload = data
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        main.postDelayed(timeout, 30_000L)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (ended) return
        if (!hasFocus && started) finishDrive(DriveExit.STOPPED)
        if (hasFocus && !started) {
            started = true
            try {
                start(checkNotNull(payload))
            } catch (_: Exception) {
                finishDrive(DriveExit.UNAVAILABLE)
            }
        }
    }

    private fun start(data: Bundle) {
        val endpoint = checkNotNull(data.getBinder("owner"))
        val audit = checkNotNull(data.getBinder("audit")).remoteAudit()
        val uri = checkNotNull(data.getString("uri"))
        val scope = DriveScope(JSONObject(checkNotNull(data.getString("scope")))) { initiator, destination, action ->
            val event = Bundle().apply {
                putString("initiator", initiator)
                putString("destination", destination)
                putString("action", action)
            }
            GuardChannel.call(endpoint, GuardChannel.EVALUATE, event).map { answer ->
                Decision.entries.firstOrNull { it.wireName == answer?.getString("decision") } ?: Decision.BLOCKED
            }
        }
        endpoint.linkToDeath(ownerDied, 0)
        owner = endpoint
        GuardChannel.call(endpoint, GuardChannel.CLAIM, Bundle().apply { putBinder("stop", stop.binder) }).accept({
            if (!ended) open(uri, scope, audit)
        }, { finishDrive(DriveExit.UNAVAILABLE) })
    }

    private fun open(uri: String, scope: DriveScope, audit: GuardAudit) {
        try {
            DriveProcess.guard(applicationContext, audit).accept({ guard ->
                if (!ended) {
                    val installed = checkNotNull(guard)
                    configuredGuard = installed
                    val host = GuardedDriveHost(this, DriveProcess.runtime(applicationContext), installed)
                    host.open(uri, scope, { finishDrive(DriveExit.TAKEOVER) },
                        onRetired = { main.post { finishDrive(DriveExit.UNAVAILABLE) } },
                        canOpen = { !ended },
                        onOpened = { rendered ->
                            page = rendered
                            setContentView(rendered.view)
                            main.removeCallbacks(timeout)
                        },
                    ).accept({}, { finishDrive(DriveExit.UNAVAILABLE) })
                }
            }, { finishDrive(DriveExit.UNAVAILABLE) })
        } catch (_: RuntimeException) {
            finishDrive(DriveExit.UNAVAILABLE)
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) finishDrive(DriveExit.TAKEOVER)
        return true
    }

    override fun onPause() {
        finishDrive(DriveExit.STOPPED)
        super.onPause()
    }

    override fun onDestroy() {
        finishDrive(DriveExit.STOPPED)
        super.onDestroy()
    }

    private fun finishDrive(reason: DriveExit) {
        if (ended) return
        ended = true
        main.removeCallbacks(timeout)
        try {
            val rendered = page
            if (rendered != null) rendered.close() else configuredGuard?.stop()?.accept({}, {})
        } finally {
            page = null
            try {
                owner?.unlinkToDeath(ownerDied, 0)
            } catch (_: NoSuchElementException) {
                // The owner process has already died.
            }
            if (DriveProcess.active === this) DriveProcess.active = null
            exit?.sendDriveMessage(DriveLaunch.EXIT, reason.ordinal)
            finish()
        }
    }

}

private object DriveProcess {
    var active: GuardedDriveActivity? = null
    private var engine: GeckoRuntime? = null
    private var installed: GeckoResult<NetworkGuard>? = null
    private var audit: GuardAudit? = null

    fun runtime(context: Context): GeckoRuntime = engine ?: createRuntime(context).also { engine = it }

    fun guard(context: Context, sink: GuardAudit): GeckoResult<NetworkGuard> {
        audit = sink
        return installed ?: NetworkGuard.install(context, runtime(context), GuardAudit { decision ->
            checkNotNull(audit).record(decision)
        }, "lemma-drive-audit.sqlite").also { result ->
            installed = result
            result.accept({}, { if (installed === result) installed = null })
        }
    }

    private fun createRuntime(context: Context): GeckoRuntime {
        val profile = File(context.noBackupFilesDir, "lemma-drive-profile")
        check(profile.isDirectory || profile.mkdir()) { "Could not create the Drive profile" }
        val settings = GeckoRuntimeSettings.Builder()
            .arguments(arrayOf("-profile", profile.absolutePath))
            .contentBlocking(strictTrackingSettings())
            .allowInsecureConnections(if (context.debuggable) GeckoRuntimeSettings.ALLOW_ALL else GeckoRuntimeSettings.HTTPS_ONLY)
            .isolatedProcessEnabled(true)
            .remoteDebuggingEnabled(false)
            .aboutConfigEnabled(false)
            .build()
        return GeckoRuntime.create(context, settings).also { it.notifyTelemetryPrefChanged(false) }
    }
}
