// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.graphics.Bitmap
import org.json.JSONObject
import org.lemma.browser.agent.AndroidDriveScheduler
import org.lemma.browser.agent.DriveAudit
import org.lemma.browser.agent.DriveGuard
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.MappedPage
import org.lemma.browser.agent.PageMapper
import org.lemma.browser.agent.PageRead
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.classify.GuardedPageReader
import org.lemma.browser.agent.reply
import org.lemma.browser.agent.tabs.DriveOpenSource
import org.lemma.browser.agent.tabs.DriveTabProfile
import org.lemma.browser.agent.tabs.DriveTabs
import org.lemma.browser.agent.tabs.PersonalDriveTabs
import org.lemma.browser.approvals.completeMapRead
import org.lemma.browser.rules.Origin
import java.net.URI
import java.util.concurrent.CompletableFuture

/** Debug-only proofs of the two native Personal read boundaries. */
object B52ReadChecks {
    fun afterAudit() {
        val tabs = DriveTabs { "private-context" }
        tabs.open("t1", DriveOpenSource.STANDALONE, null, null)
        tabs.select("t1")
        val binding = checkNotNull(tabs.switchOwner("t1", DriveTabProfile.PERSONAL)).after.binding
        val top = checkNotNull(Origin.parse("https://shop.test"))
        val child = checkNotNull(Origin.parse("https://forms.test"))
        var now = 0L
        val grants = PersonalDriveTabs(tabs) { now }
        check(grants.allowAfterScreenLock(binding, child, true))
        now++
        check(grants.allowAfterScreenLock(binding, top, true))
        val both = checkNotNull(grants.scope(binding, top))
        val reply = PageRead().reply({ grants.scope(binding, top) == both }) { _, _ ->
            error("An ordinary map must never pin a child")
        }
        val context = StepContext(DriveStep.ReadMap, binding.tabRef, URI("https://shop.test/application"))
        val proof = PageMapper.SnapshotProof("1-2-3:1", context.page.toString(), 1L, Any(), both)
        val thumbnail = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val page = MappedPage(JSONObject().put("id", proof.snapshot), thumbnail).also { it.snapshotProof = proof }
        val audit = DriveAudit { event ->
            check(event.outcome == StepOutcome.APPLIED)
            now = both.expiresAt
            check(grants.permitsRead(binding, top) && !grants.permitsRead(binding, child))
        }
        audit.completeMapRead(context, page, PageMapper.ReadPublication(proof, null), reply)
        check(reply.isCompletedExceptionally && thumbnail.isRecycled)
    }

    /** The same browser read overloads as the two guarded seats, even with a permissive outer guard. */
    fun guardedPaths(browser: GeckoDriveBrowser): CompletableFuture<Unit> {
        val binding = checkNotNull(browser.readBinding())
        check(browser.currentTabBinding()?.profile == DriveTabProfile.PERSONAL && binding.personalScope == null)
        val guard = DriveGuard {
            CompletableFuture.completedFuture(object : GuardLease {
                override fun finish() = CompletableFuture.completedFuture(true)
                override fun cancel() = Unit
            })
        }
        val classified = GuardedPageReader(browser, guard, AndroidDriveScheduler())
        fun rejected(read: CompletableFuture<*>) = read.handle { value, failure ->
            check(value == null && failure != null)
        }
        return rejected(browser.read(binding, PageRead())).thenCompose {
            rejected(classified.read(binding, PageRead(publish = true), { true }))
        }.thenCompose {
            rejected(classified.read(binding, PageRead(), { true }, reviewOnly = true))
        }.thenApply {
            check(browser.readBinding() == binding)
        }
    }
}
