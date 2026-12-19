// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.agent.classify.ClassifiedStepRunner
import org.lemma.browser.agent.tabs.DriveObservationHost
import org.lemma.browser.agent.tabs.DriveObservations
import org.lemma.browser.agent.tabs.DriveWait
import org.lemma.browser.agent.tabs.ObservationSample
import org.lemma.browser.agent.tabs.ObservationSeat
import org.lemma.browser.agent.tabs.ObservationWindow
import org.lemma.browser.agent.tabs.ObservedControl
import org.lemma.browser.agent.tabs.ObservedMedia
import org.lemma.browser.agent.tabs.projectControl
import org.lemma.browser.agent.tabs.projectMedia
import org.lemma.browser.core.BrowserRuntime
import java.util.concurrent.CompletableFuture

/** Share the two seats' existing read, audit and classified ACT paths. No additional renderer port. */
internal fun geckoObservations(
    scheduler: DriveScheduler,
    host: DriveObservationHost,
    browser: GeckoDriveBrowser,
    runner: ClassifiedStepRunner,
    expiresAt: () -> Long?,
    read: (PageRead) -> CompletableFuture<MappedPage>,
    act: (BoundDriveStep, (DriveStep, DriveStep) -> Boolean) -> CompletableFuture<List<StepResult>>,
) = DriveObservations(scheduler, host, object : ObservationSeat {
    override fun checkThread() = BrowserRuntime.requireUiThread()
    override fun watch(listener: () -> Unit) = browser.watchObservedTab(listener)
    override fun publishedRevision() = browser.publishedRevision

    override fun window(acting: Boolean): ObservationWindow? {
        val end = expiresAt() ?: return null
        if (runner.state.mode != DriveMode.DRIVING &&
            !(acting && runner.state.mode == DriveMode.WAITING_FOR_YOU)) return null
        // During an action the classified runner itself owns the read and write gates.
        return browser.observationWindow(end) { acting || runner.canRead(it) }
    }

    override fun sample(condition: DriveWait): CompletableFuture<ObservationSample> {
        val request = when (condition) {
            is DriveWait.MediaReady -> PageRead.mediaInfo()
            else -> PageRead(PageScope.PAGE, publish = condition != DriveWait.PageReady)
        }
        val pending = read(request)
        val result = pending.thenApply { page ->
            val proof = checkNotNull(page.snapshotProof)
            check(proof.snapshot == page.data.opt("id"))
            observationSample(page.data, condition)
        }
        result.whenComplete { _, _ -> if (result.isCancelled) pending.cancel(false) }
        return result
    }

    override fun runClassified(
        step: BoundDriveStep, current: () -> Boolean, renew: (DriveStep, DriveStep) -> Boolean,
    ) = runner.stepRunner.runObserved(current) { act(step, renew) }
}).also {
    // Recheck at Gecko's final pre-input boundary. Polling an issued navigation must use its actual receipt.
    browser.beforeObservedDispatch = runner.stepRunner::mayDispatchObserved
}

/** The only projection from a guarded, already redacted map. Never return labels, values, URLs or titles. */
internal fun observationSample(data: JSONObject, condition: DriveWait): ObservationSample {
    val id = data.getString("id")
    if (condition is DriveWait.MediaReady) {
        return projectMedia(id, condition, data.getJSONArray("media").entries().map { entry ->
            ObservedMedia(entry.opt("element_id") as? String, entry.opt("source") as? String,
                entry.opt("kind") as? String, (entry.opt("current_s") as? Number)?.toLong(),
                (entry.opt("duration_s") as? Number)?.toLong())
        })
    }
    check(data.opt("untrusted") == true && data.opt("scope") == "page" && data.opt("sinceLast") == JSONObject.NULL)
    if (condition == DriveWait.PageReady) return ObservationSample(id, true)
    // A truncated map cannot prove uniqueness. Cross-origin frame refs are regenerated on every map.
    check(data.opt("truncated") == false)
    return projectControl(id, condition, data.getJSONArray("elements").entries().map { entry ->
        val screened = !entry.has("frame") && !entry.has("value") && entry.opt("unreadable") != true
        val field = (condition as? DriveWait.ValueChange)?.state?.field
        ObservedControl(entry.getString("ref"), entry.opt("role") as? String, entry.opt("name") as? String,
            screened, field?.let { entry.optJSONObject("states")?.opt(it) })
    })
}

private fun JSONArray.entries() = (0 until length()).asSequence().map { getJSONObject(it) }
