// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.content.Context
import android.graphics.Bitmap
import org.lemma.browser.agent.AndroidDriveScheduler
import org.lemma.browser.agent.DriveAudit
import org.lemma.browser.agent.DriveGuard
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.DriveTab
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.MappedPage
import org.lemma.browser.agent.PageMapper
import org.lemma.browser.agent.PageRead
import org.lemma.browser.agent.PageScope
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepRunner
import org.lemma.browser.approvals.completeMapRead
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

/** Gives Drive instrumentation the runtime already owned by the debug browser activity. */
object DriveRuntimeFixture {
    fun runtime(context: Context): GeckoRuntime = BrowserRuntime.personalFixtureRuntime(context)

    class ProofTrace {
        private val stages = ArrayDeque<String>()

        fun attach(session: GeckoSession, extension: WebExtension) {
            val mapper = session.webExtensionController.getMessageDelegate(extension, "lemma.page_map") as PageMapper
            mapper.onProofResult = { operation, status ->
                if (operation != "input-locate" && operation != "read") {
                    val stage = "$operation=$status"
                    if (stages.lastOrNull() != stage) {
                        if (stages.size == 32) stages.removeFirst()
                        stages.addLast(stage)
                    }
                }
            }
        }

        override fun toString(): String = stages.joinToString(", ")
    }

    private val allowRead = DriveGuard {
        CompletableFuture.completedFuture(object : GuardLease {
            override fun finish() = CompletableFuture.completedFuture(true)
            override fun cancel() = Unit
        })
    }

    /** Run the seat's guarded publication against the already-owned loopback session. */
    fun auditedRead(
        browser: GeckoDriveBrowser,
        request: PageRead = PageRead(PageScope.PAGE),
        guard: DriveGuard = allowRead,
        screenshot: (Bitmap?) -> Unit = {},
        audit: DriveAudit,
    ): CompletableFuture<MappedPage> {
        val binding = checkNotNull(browser.readBinding())
        return guardedRead(browser, binding, request, guard, screenshot, audit) { true }
    }

    fun auditedTabs(
        browser: GeckoDriveBrowser, runner: StepRunner, guard: DriveGuard = allowRead, audit: DriveAudit,
    ): CompletableFuture<List<DriveTab>> {
        val binding = checkNotNull(browser.readBinding())
        val state = runner.state
        return runner.readTabs(binding.context, { browser.readBinding() == binding }) {
            guardedRead(browser, binding, PageRead(), guard, {}, audit) {
                state === runner.state && runner.canRead(binding.context)
            }.thenApply { it.tabLabel(binding.context.page) }
        }
    }

    private fun guardedRead(
        browser: GeckoDriveBrowser, binding: GeckoDriveBrowser.ReadBinding, request: PageRead, guard: DriveGuard,
        screenshot: (Bitmap?) -> Unit, audit: DriveAudit, authorized: () -> Boolean,
    ): CompletableFuture<MappedPage> {
        val scheduler = AndroidDriveScheduler()
        val ui = Executor { task -> scheduler.dispatch(task::run) }
        val reply = CompletableFuture<MappedPage>()
        var lease: GuardLease? = null
        var page: MappedPage? = null
        fun current() = browser.readBinding() == binding && authorized()
        fun publish(publication: PageMapper.ReadPublication?) {
            val verified = publication?.takeIf { current() }
            if (verified == null) runCatching { lease?.cancel() }
            runCatching { audit.completeMapRead(binding.context, page, verified, reply) }
        }
        try {
            guard.arm(binding.context).thenComposeAsync<PageMapper.ReadPublication?>({ armed ->
                lease = armed
                if (armed == null || !current()) CompletableFuture.completedFuture(null)
                else browser.read(binding, request).thenCompose { loaded ->
                    page = loaded
                    screenshot(loaded.screenshot)
                    browser.validateReadAfterGuard(binding, loaded, armed, ::current)
                }
            }, ui).whenCompleteAsync({ publication, failure ->
                publish(publication.takeIf { failure == null })
            }, ui)
        } catch (_: RuntimeException) {
            publish(null)
        }
        return reply
    }

    fun readTabs(runner: StepRunner, tab: String, page: URI, bound: () -> Boolean, read: () -> CompletableFuture<String>) =
        runner.readTabs(StepContext(DriveStep.ReadMap, tab, page), bound, read)
}
