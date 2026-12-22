// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.agent.DriveAudit
import org.lemma.browser.agent.DriveGuard
import org.lemma.browser.agent.DrivePolicy
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveState
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.PageRead
import org.lemma.browser.agent.PageScope
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.approval.ApprovalAuthority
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
): ClassifiedStepRunner = classifiedRunner(browser, this, classifier, guard, audit, scheduler, onState, onBlocked)

fun ClassifiedDrivePolicy.runner(
    browser: GeckoDriveBrowser,
    guard: DriveGuard,
    audit: DriveAudit,
    scheduler: DriveScheduler,
    approvalAuthority: ApprovalAuthority,
    onState: (DriveState) -> Unit = {},
    onBlocked: (StepKind) -> Unit = {},
): ClassifiedStepRunner = classifiedRunner(browser, this, classifier, guard, audit, scheduler, onState, onBlocked,
    approvalAuthority)

internal fun classifiedRunner(
    browser: GeckoDriveBrowser,
    policy: DrivePolicy,
    classifier: DriveClassifier,
    guard: DriveGuard,
    audit: DriveAudit,
    scheduler: DriveScheduler,
    onState: (DriveState) -> Unit = {},
    onBlocked: (StepKind) -> Unit = {},
    approvalAuthority: ApprovalAuthority? = null,
): ClassifiedStepRunner {
    val review = ReviewPageCheck(classifier)
    val refs = ReviewReferences()
    review.onReferences = refs::observe
    return ClassifiedStepRunner(browser, policy, guard, audit, scheduler,
        { canRead -> review.examine(browser, guard, scheduler, canRead) }, onState, onBlocked,
        { steps, canRead ->
            refs.clear()
            val binding = browser.readBinding()
            if (binding == null) CompletableFuture.completedFuture(Unit)
            else refs.capture(steps) { step ->
                // Capture is sequential. An earlier asynchronous preparation may outlive the
                // document, its policy, or the entire classified job.
                if (browser.readBinding() == binding && canRead(binding.context) && browser.readBinding() == binding) {
                    browser.prepare(step)
                } else CompletableFuture.completedFuture(null)
            }
        }, refs::renew, approvalAuthority)
}

/** Runs on the trusted B12 page-map result for the currently selected Drive document. */
class ReviewPageCheck(private val classifier: DriveClassifier) {
    internal var onReferences: (StepContext, String, List<ReviewReference>) -> Unit = { _, _, _ -> }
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
        val reader = GuardedPageReader(browser, guard, scheduler)
        var pending: CompletableFuture<GuardedPage>? = null
        fun authorized() = !checked.isDone && canRead(binding.context)
        checked.whenComplete { _, _ -> scheduler.dispatch { pending?.cancel(false) } }

        fun read(reviewOnly: Boolean = false): CompletionStage<GuardedPage> =
            reader.read(binding, PageRead(scope = PageScope.PAGE), ::authorized, reviewOnly = reviewOnly).also { pending = it }

        fun inspectRead(read: GuardedPage): ReviewPage? {
            if (browser.readBinding() != binding || !authorized()) throw IncompleteReview()
            val page = read.page
            page.sourceProof = read.publication.sourceProof
            val entries = page.data.getJSONArray("elements")
            val references = buildList {
                for (index in 0 until entries.length()) {
                    val entry = entries.getJSONObject(index)
                    add(ReviewReference(entry.getString("ref"), entry.getString("role"), entry.getString("name"), entry.optString("type")))
                    val options = entry.optJSONArray("options")
                    if (options != null) for (option in 0 until options.length()) {
                        val value = options.getJSONObject(option)
                        add(ReviewReference(value.getString("ref"), "option", value.getString("name")))
                    }
                }
            }
            onReferences(binding.context, page.data.getString("id"), references)
            return inspect(page.data, url)?.also { evidence ->
                evidence.originForAudit = { if (browser.readBinding() == binding) page.displayOrigin(url) else null }
            }
        }
        read().thenComposeAsync({ full ->
            val observed = inspectRead(full)
            if (observed != null || completePage(full.page.data)) CompletableFuture.completedFuture(observed)
            else read(reviewOnly = true).thenApply { semantic ->
                inspectRead(semantic) ?: if (completePage(semantic.page.data)) null else throw IncompleteReview()
            }
        }, ui).whenComplete { evidence, failure ->
            if (failure == null) checked.complete(evidence) else checked.completeExceptionally(failure)
        }
        return checked
    }

    fun examine(page: JSONObject): ReviewPage? = inspect(page, URI(page.getString("url")))
        ?: if (completePage(page)) null else throw IncompleteReview()

    private fun completePage(page: JSONObject) = page.opt("truncated") == false && page.optString("scope") == "page"

    private fun inspect(page: JSONObject, url: URI): ReviewPage? {
        require(page.opt("untrusted") == true && page.opt("sinceLast") == JSONObject.NULL)
        val list = page.getJSONArray("elements")
        val elements = buildList {
            for (index in 0 until list.length()) {
                val element = list.getJSONObject(index)
                val action = element.optJSONObject("form")?.opt("action") as? String
                addAll(ReviewElement(element.getString("role"), element.getString("name"), element.optString("type"),
                    element.optString("autocomplete"), action?.let { runCatching { URI(it) }.getOrNull() })
                    .evidence(element.optString("container")))
            }
        }
        return classifier.review(url, elements)?.let { ReviewPage(url, it) }
    }
}
