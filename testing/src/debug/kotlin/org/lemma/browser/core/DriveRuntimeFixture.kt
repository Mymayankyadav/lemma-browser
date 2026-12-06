// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.content.Context
import org.lemma.browser.agent.DriveAudit
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.DriveTab
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.MappedPage
import org.lemma.browser.agent.PageRead
import org.lemma.browser.agent.PageScope
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepRunner
import org.lemma.browser.approvals.completeMapRead
import org.mozilla.geckoview.GeckoRuntime
import java.net.URI
import java.util.concurrent.CompletableFuture

/** Gives Drive instrumentation the runtime already owned by the debug browser activity. */
object DriveRuntimeFixture {
    fun runtime(context: Context): GeckoRuntime = BrowserRuntime.personalFixtureRuntime(context)

    /** Run the seat's audited read completion against the already-owned loopback session. */
    fun auditedRead(browser: GeckoDriveBrowser, audit: DriveAudit): CompletableFuture<MappedPage> {
        val binding = checkNotNull(browser.readBinding())
        return browser.read(binding, PageRead(PageScope.PAGE)).thenCompose { page ->
            CompletableFuture<MappedPage>().also { reply ->
                audit.completeMapRead(binding.context, page, browser.readBinding() == binding, reply)
            }
        }
    }

    fun auditedTabs(browser: GeckoDriveBrowser, runner: StepRunner, audit: DriveAudit): CompletableFuture<List<DriveTab>> {
        val binding = checkNotNull(browser.readBinding())
        return runner.readTabs(binding.context, { browser.readBinding() == binding }) {
            auditedRead(browser, audit).thenApply { it.tabLabel(binding.context.page) }
        }
    }

    fun readTabs(runner: StepRunner, tab: String, page: URI, bound: () -> Boolean, read: () -> CompletableFuture<String>) =
        runner.readTabs(StepContext(DriveStep.ReadMap, tab, page), bound, read)
}
