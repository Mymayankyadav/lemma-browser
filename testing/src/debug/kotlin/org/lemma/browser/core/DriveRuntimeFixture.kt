// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.content.Context
import org.lemma.browser.agent.DriveAudit
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.MappedPage
import org.lemma.browser.agent.PageRead
import org.lemma.browser.agent.PageScope
import org.lemma.browser.approvals.completeMapRead
import org.mozilla.geckoview.GeckoRuntime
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
}
