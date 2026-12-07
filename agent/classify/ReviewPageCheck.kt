// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.agent.DriveAudit
import org.lemma.browser.agent.DriveGuard
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveState
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.MappedPage
import org.lemma.browser.agent.PageRead
import org.lemma.browser.agent.PageScope
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepKind
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Executor

/** The Drive host uses this runner with its existing foreground, approval and guard controls. */
fun ClassifiedDrivePolicy.runner(
    browser: GeckoDriveBrowser,
    guard: DriveGuard,
    audit: DriveAudit,
    scheduler: DriveScheduler,
    onState: (DriveState) -> Unit = {},
    onBlocked: (StepKind) -> Unit = {},
): ClassifiedStepRunner {
    val review = ReviewPageCheck(classifier)
    return ClassifiedStepRunner(browser, this, guard, audit, scheduler,
        { canRead -> review.examine(browser, guard, scheduler, canRead) }, onState, onBlocked)
}

/** Runs on the trusted B12 page-map result for the currently selected Drive document. */
class ReviewPageCheck(private val classifier: DriveClassifier) {
    internal fun examine(
        browser: GeckoDriveBrowser,
        guard: DriveGuard,
        scheduler: DriveScheduler,
        canRead: (StepContext) -> Boolean,
    ): CompletableFuture<ReviewPage?> {
        val binding = checkNotNull(browser.readBinding()) { "The review page is loading" }
        val url = binding.context.page
        // The bound URL can require handoff before B11 grants any DOM read.
        classifier.review(url, emptyList())?.let { return CompletableFuture.completedFuture(ReviewPage(url, it)) }
        if (!canRead(binding.context)) throw ReviewReadUnavailable()
        val checked = CompletableFuture<ReviewPage?>()
        val ui = Executor { task -> scheduler.dispatch(task::run) }
        var lease: GuardLease? = null
        fun current() = !checked.isDone && browser.readBinding() == binding && canRead(binding.context)
        checked.whenComplete { _, _ -> scheduler.dispatch {
            val pending = lease
            lease = null
            runCatching { pending?.cancel() }
        } }

        fun read(scope: PageScope): CompletionStage<MappedPage> {
            if (!current()) throw IncompleteReview()
            return guard.arm(binding.context).thenComposeAsync({ armed ->
                if (armed == null || !current()) {
                    runCatching { armed?.cancel() }
                    throw IncompleteReview()
                }
                lease = armed
                browser.read(binding, PageRead(scope = scope)).thenComposeAsync({ page ->
                    if (!current()) throw IncompleteReview()
                    browser.validateReadAfterGuard(binding, page, armed, ::current).thenApplyAsync({ proof ->
                        if (proof == null || proof.snapshot !== page.snapshotProof || !current()) throw IncompleteReview()
                        page.sourceProof = proof.sourceProof
                        lease = null
                        page
                    }, ui)
                }, ui)
            }, ui)
        }
        fun inspectRead(page: MappedPage): ReviewPage? {
            if (!current()) throw IncompleteReview()
            return inspect(page.data, url)?.also { evidence ->
                evidence.originForAudit = { if (browser.readBinding() == binding) page.displayOrigin(url) else null }
            }
        }
        read(PageScope.PAGE).thenComposeAsync({ full ->
            val observed = inspectRead(full)
            if (observed != null || full.data.opt("truncated") == false) CompletableFuture.completedFuture(observed)
            else read(PageScope.VIEWPORT).thenApply { visible -> inspectRead(visible) ?: throw IncompleteReview() }
        }, ui).whenComplete { evidence, failure ->
            if (failure == null) checked.complete(evidence) else checked.completeExceptionally(failure)
        }
        return checked
    }

    fun examine(page: JSONObject): ReviewPage? = inspect(page, URI(page.getString("url"))) ?: when {
        page.opt("truncated") == false && page.optString("scope") == "page" -> null
        else -> throw IncompleteReview()
    }

    private fun inspect(page: JSONObject, url: URI): ReviewPage? {
        require(page.opt("untrusted") == true && page.opt("sinceLast") == JSONObject.NULL)
        val list = page.getJSONArray("elements")
        val elements = List(list.length()) { index ->
            val element = list.getJSONObject(index)
            val action = element.optJSONObject("form")?.opt("action") as? String
            ReviewElement(element.getString("role"), element.getString("name"), element.optString("type"),
                element.optString("autocomplete"), action?.let { runCatching { URI(it) }.getOrNull() })
        }
        return classifier.review(url, elements)?.let { ReviewPage(url, it) }
    }
}
