// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.app.Activity
import org.lemma.browser.agent.DriveGuard
import org.lemma.browser.agent.DrivePolicy
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.classify.ClassifiedGeckoDriveSeat
import org.lemma.browser.agent.classify.DriveClassifier
import org.lemma.browser.approvals.LemmaTokens
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension
import java.net.URI
import java.util.concurrent.CompletableFuture

/** Exercise the real seat and its dispatch observer on a single synthetic loopback page. */
object B48WaitSeatFixture {
    fun open(activity: Activity, runtime: GeckoRuntime, extension: WebExtension): ClassifiedGeckoDriveSeat {
        val page = URI("http://127.0.0.1:8766/wait-bar")
        val policy = DrivePolicy { context ->
            val step = context.step
            if (context.page == page && context.destination == null &&
                (step == DriveStep.ReadMap || step is DriveStep.Key || step is DriveStep.Wait)
            ) StepPermission.Allow else StepPermission.Block
        }
        val guard = DriveGuard { context ->
            CompletableFuture.completedFuture(if (context.page != page) null else object : GuardLease {
                override fun finish() = CompletableFuture.completedFuture(true)
                override fun cancel() = Unit
            })
        }
        return ClassifiedGeckoDriveSeat(activity, runtime, extension, page, LemmaTokens.warmPaper,
            policy, DriveClassifier(), guard, {}, { it == page }, { false }, { _, _ -> }, onStop = {})
    }
}
