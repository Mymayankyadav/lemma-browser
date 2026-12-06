// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.app.Activity
import android.view.View
import android.view.WindowManager
import org.lemma.browser.agent.AndroidDriveScheduler
import org.lemma.browser.agent.DriveAudit
import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.DriveGeckoView
import org.lemma.browser.agent.DriveGuard
import org.lemma.browser.agent.DriveLifecycle
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DriveRulePolicy
import org.lemma.browser.agent.DriveState
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.DriveTab
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.MappedPage
import org.lemma.browser.agent.PageRead
import org.lemma.browser.agent.PageScope
import org.lemma.browser.agent.PauseReason
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.StepResult
import org.lemma.browser.agent.StepRunner
import org.lemma.browser.agent.StepTarget
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebResponse
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

internal fun DriveAudit.completeMapRead(
    context: StepContext, page: MappedPage?, allowed: Boolean, reply: CompletableFuture<MappedPage>,
) {
    record(DriveAuditEvent(context.step.kind, context.tabId, page?.displayOrigin(context.page),
        if (allowed) StepOutcome.APPLIED else StepOutcome.BLOCKED))
    if (allowed) reply.complete(checkNotNull(page))
    else reply.completeExceptionally(IllegalStateException("Page map was blocked"))
}

/** Owns the native browser plane. The activity attaches [view] and presents a trusted setup request. */
class GeckoDriveSeat(
    private val activity: Activity,
    runtime: GeckoRuntime,
    extension: WebExtension,
    initialPage: URI,
    theme: LemmaColors,
    policy: DriveRulePolicy,
    private val guard: DriveGuard,
    private val audit: DriveAudit,
    allowsUri: (URI) -> Boolean,
    receiveDownload: (WebResponse) -> Boolean,
    onTabSession: (String, GeckoSession) -> Unit,
    private val onStop: () -> Unit,
) : AutoCloseable {
    private val scheduler = AndroidDriveScheduler()
    private val gecko = DriveGeckoView(activity)
    private lateinit var runner: StepRunner
    private val lifecycle = DriveLifecycle(activity, gecko) { reason ->
        if (::runner.isInitialized) runner.pause(reason)
    }
    private val browser = GeckoDriveBrowser(gecko, runtime, extension, lifecycle::isAvailable, allowsUri, receiveDownload, onTabSession)
    private var endAt = 0L
    private var started = false
    private var expiry: AutoCloseable? = null
    private var client = ""
    private var task = ""
    private class Read(val binding: GeckoDriveBrowser.ReadBinding, val state: DriveState) {
        val reply = CompletableFuture<MappedPage>()
        var lease: GuardLease? = null
        var deadline: AutoCloseable? = null
        var target: StepTarget? = null
    }

    private var reading: Read? = null
    private var closed = false
    private val hadKeepScreenOn = activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0

    val view = DriveChrome(activity, theme, scheduler, { runner.pause(PauseReason.TAKE_OVER) }, {
        runner.giveBack()
    }, { runner.stop() }, { id, choice -> runner.decide(id, choice) }, browser::crop, browser::locate, { runner.pause(it) })

    init {
        runner = StepRunner(browser, policy, guard, audit, scheduler, ::display, { view.showBlocked() })
        view.setBrowserView(gecko)
        browser.openOwnerPage(initialPage)
    }

    fun showSetup(request: DriveSetupRequest, configure: (DriveSetupSelection) -> Boolean) {
        if (closed || started) return
        view.showSetup(request) start@{ selection ->
            if (!lifecycle.isAvailable() || !configure(selection)) return@start false
            client = request.client
            task = selection.task
            val duration = selection.minutes * 60_000L
            endAt = scheduler.nowMillis() + duration
            if (!runner.giveBack()) return@start false
            started = true
            expiry = scheduler.after(duration, runner::stop)
            true
        }
    }

    fun run(steps: List<DriveStep>): CompletableFuture<List<StepResult>> =
        if (reading == null) runner.run(steps) else failed("A page map is in progress")

    fun read(request: PageRead = PageRead()): CompletableFuture<MappedPage> {
        val binding = browser.readBinding()
        if (binding == null || reading != null || !runner.canRead(binding.context)) return failed("Drive cannot read this page")
        val job = Read(binding, runner.state)
        reading = job
        job.deadline = scheduler.after(15_000) { completeRead(job, null) }
        try {
            guard.arm(binding.context).deliver { lease, error ->
                if (reading !== job || error != null || lease == null ||
                    browser.readBinding() != binding || !runner.canRead(binding.context)
                ) {
                    runCatching { lease?.cancel() }
                    completeRead(job, null)
                } else {
                    job.lease = lease
                    if (request.scope == PageScope.ELEMENT) {
                        browser.readTarget(binding, request).deliver { target, failure ->
                            if (reading !== job || target == null || failure != null) completeRead(job, null)
                            else {
                                job.target = target
                                try {
                                    renderState(runner.state)
                                    view.afterReadOutline(target) {
                                        if (reading === job) readPage(job, request, lease)
                                    }
                                } catch (_: RuntimeException) {
                                    completeRead(job, null)
                                }
                            }
                        }
                    } else readPage(job, request, lease)
                }
            }
        } catch (_: RuntimeException) {
            completeRead(job, null)
        }
        return job.reply
    }

    private fun readPage(job: Read, request: PageRead, lease: GuardLease) {
        browser.read(job.binding, request).deliver { page, failure ->
            if (reading !== job || failure != null || page == null) {
                page?.screenshot?.recycle()
                completeRead(job, null)
            } else verifyRead(job, lease, page)
        }
    }

    private fun verifyRead(job: Read, lease: GuardLease, page: MappedPage) {
        try {
            lease.finish().deliver { allowed, error ->
                if (error == null && allowed == true) completeRead(job, page)
                else {
                    page.screenshot?.recycle()
                    completeRead(job, null)
                }
            }
        } catch (_: RuntimeException) {
            page.screenshot?.recycle()
            completeRead(job, null)
        }
    }

    private fun completeRead(job: Read, page: MappedPage?) {
        if (reading !== job) {
            page?.screenshot?.recycle()
            return
        }
        reading = null
        job.deadline?.close()
        if (job.target != null) runCatching { renderState(runner.state) }
        val context = job.binding.context
        val allowed = page != null && job.state === runner.state &&
            browser.readBinding() == job.binding && runner.canRead(context)
        if (!allowed) {
            page?.screenshot?.recycle()
            runCatching { job.lease?.cancel() }
        }
        try {
            audit.completeMapRead(context, page, allowed, job.reply)
        } catch (failure: RuntimeException) {
            if (allowed) page?.screenshot?.recycle()
            job.reply.completeExceptionally(failure)
            runner.stop()
        }
    }

    private fun <T> CompletionStage<T>.deliver(receive: (T?, Throwable?) -> Unit) {
        whenComplete { value, failure -> scheduler.dispatch { receive(value, failure) } }
    }

    private fun <T> failed(message: String): CompletableFuture<T> =
        CompletableFuture<T>().apply { completeExceptionally(IllegalStateException(message)) }

    fun tabBadges(): List<Pair<String, View>> = runner.tabs().map { it.id to view.tabBadge(it) }
    fun listTabs(): CompletableFuture<List<DriveTab>> {
        val binding = browser.readBinding() ?: return failed("Drive cannot read the tab list")
        return runner.readTabs(binding.context, { browser.readBinding() == binding }) {
            read().thenApply { page -> page.tabLabel(binding.context.page) }
        }
    }

    fun setTabTray(tray: View?) = view.setTabTray(tray)

    fun onPictureInPictureModeChanged(active: Boolean) = lifecycle.onPictureInPictureModeChanged(active)

    private fun display(state: DriveState) {
        if (state.mode != DriveMode.DRIVING) reading?.let { completeRead(it, null) }
        val keepOn = state.mode == DriveMode.DRIVING || state.mode == DriveMode.WAITING_FOR_YOU
        if (keepOn) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else if (!hadKeepScreenOn) activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        renderState(state)
        if (state.mode == DriveMode.STOPPED) {
            expiry?.close()
            expiry = null
            onStop()
        }
    }

    private fun renderState(state: DriveState) {
        val target = reading?.takeIf { it.state === state }?.target
        view.update(if (target == null) state else state.copy(activeTarget = target), client, task, endAt)
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            runner.stop()
        } finally {
            try {
                lifecycle.close()
            } finally {
                browser.close()
            }
        }
    }
}
