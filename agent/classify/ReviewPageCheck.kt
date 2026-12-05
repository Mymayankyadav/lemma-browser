// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.agent.DriveAudit
import org.lemma.browser.agent.DriveGuard
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveState
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.PageRead
import org.lemma.browser.agent.PageScope
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepKind
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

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
    return ClassifiedStepRunner(browser, this, guard, audit, scheduler, { canRead -> review.examine(browser, canRead) },
        onState, onBlocked)
}

/** Runs on the trusted B12 page-map result for the currently selected Drive document. */
class ReviewPageCheck(private val classifier: DriveClassifier) {
    internal fun examine(browser: GeckoDriveBrowser, canRead: (StepContext) -> Boolean): CompletionStage<ReviewPage?> {
        val binding = checkNotNull(browser.readBinding()) { "The review page is loading" }
        val url = binding.context.page
        // The bound URL can require handoff before B11 grants any DOM read.
        classifier.review(url, emptyList())?.let { return CompletableFuture.completedFuture(ReviewPage(url, it)) }
        fun read(scope: PageScope): CompletionStage<JSONObject> {
            if (!canRead(binding.context)) throw IncompleteReview()
            return browser.read(binding, PageRead(scope = scope)).thenApply { page ->
                if (!canRead(binding.context)) throw IncompleteReview()
                page.data
            }
        }
        return read(PageScope.PAGE).thenCompose { full ->
            val observed = inspect(full)
            if (observed != null || full.opt("truncated") == false) CompletableFuture.completedFuture(observed)
            else read(PageScope.VIEWPORT).thenApply { visible -> inspect(visible) ?: throw IncompleteReview() }
        }
    }

    fun examine(page: JSONObject): ReviewPage? = inspect(page) ?: when {
        page.opt("truncated") == false && page.optString("scope") == "page" -> null
        else -> throw IncompleteReview()
    }

    private fun inspect(page: JSONObject): ReviewPage? {
        require(page.opt("untrusted") == true && page.opt("sinceLast") == JSONObject.NULL)
        val url = URI(page.getString("url"))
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
