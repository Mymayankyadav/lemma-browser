// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.agent.DriveAudit
import org.lemma.browser.agent.DriveGuard
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveState
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.PageRead
import org.lemma.browser.agent.PageScope
import org.lemma.browser.agent.StepKind
import org.json.JSONObject
import java.net.URI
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
    return ClassifiedStepRunner(browser, this, guard, audit, scheduler, { review.examine(browser) }, onState, onBlocked)
}

/** Runs on the trusted B12 page-map result for the currently selected Drive document. */
class ReviewPageCheck(private val classifier: DriveClassifier) {
    fun examine(browser: GeckoDriveBrowser): CompletionStage<ReviewPage?> =
        browser.read(PageRead(scope = PageScope.PAGE)).thenApply { examine(it.data) }

    fun examine(page: JSONObject): ReviewPage? {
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
