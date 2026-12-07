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
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import org.lemma.browser.agent.payment.PaymentPrompt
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
    private var content: LinearLayout? = null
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
        val audit = AuditChannel(checkNotNull(data.getBundle("audit")))
        val uri = checkNotNull(data.getString("uri"))
        endpoint.linkToDeath(ownerDied, 0)
        owner = endpoint
        GuardChannel.claimDrive(endpoint, stop.binder).accept({ config ->
            if (!ended && config != null) {
                open(uri, DriveScope(config, audit) { initiator, destination, action ->
                    val event = Bundle().apply {
                        putString("initiator", initiator)
                        putString("destination", destination)
                        putString("action", action)
                    }
                    GuardChannel.call(endpoint, GuardChannel.EVALUATE, event).map { answer ->
                        Decision.entries.firstOrNull { it.wireName == answer?.getString("decision") } ?: Decision.BLOCKED
                    }
                }, audit)
            }
        }, { finishDrive(DriveExit.UNAVAILABLE) })
    }

    private fun open(uri: String, scope: DriveScope, audit: AuditChannel) {
        try {
            DriveProcess.guard(applicationContext, audit).accept({ guard ->
                if (!ended) {
                    val installed = checkNotNull(guard)
                    configuredGuard = installed
                    val host = GuardedDriveHost(this, DriveProcess.runtime(applicationContext), installed)
                    host.open(uri, scope, { finishDrive(DriveExit.TAKEOVER) },
                        onRetired = { main.post { finishDrive(DriveExit.UNAVAILABLE) } },
                        canOpen = { !ended },
                        onPaymentHandoff = ::showPaymentHandoff,
                        onOpened = { rendered ->
                            page = rendered
                            val layout = LinearLayout(this).apply {
                                orientation = LinearLayout.VERTICAL
                                addView(rendered.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
                            }
                            content = layout
                            setContentView(layout)
                            main.removeCallbacks(timeout)
                        },
                    ).accept({}, { finishDrive(DriveExit.UNAVAILABLE) })
                }
            }, { finishDrive(DriveExit.UNAVAILABLE) })
        } catch (_: RuntimeException) {
            finishDrive(DriveExit.UNAVAILABLE)
        }
    }

    private fun showPaymentHandoff(site: String) {
        val layout = content ?: return
        if (ended) return
        val padding = (16 * resources.displayMetrics.density).toInt()
        val band = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, 0)
            addView(TextView(this@GuardedDriveActivity).apply {
                text = PaymentPrompt(site, null).text
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            })
            addView(TextView(this@GuardedDriveActivity).apply { text = "Drive is paused" })
            addView(Button(this@GuardedDriveActivity).apply {
                text = "Stop"
                setOnClickListener { finishDrive(DriveExit.STOPPED) }
            })
        }
        layout.addView(band, 0)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (page?.paused == true) return super.dispatchTouchEvent(event)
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
            content = null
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

    fun runtime(context: Context): GeckoRuntime = engine ?: createRuntime(context).also { engine = it }

    fun guard(context: Context, sink: AuditChannel): GeckoResult<NetworkGuard> {
        return installed ?: NetworkGuard.install(context, runtime(context), sink, "lemma-drive-audit.sqlite").also { result ->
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
