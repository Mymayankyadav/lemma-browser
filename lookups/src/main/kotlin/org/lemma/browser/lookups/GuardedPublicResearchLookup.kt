// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import android.content.Context
import org.lemma.browser.agent.classify.ReviewElement
import org.lemma.browser.guard.AuditDestination
import org.lemma.browser.guard.ResearchDocuments
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

data class PublicResearchDocument(
    val url: String,
    val title: String,
    val publicText: String,
    val favicon: String? = null,
    val elements: List<ReviewElement> = emptyList(),
)

fun interface PublicResearchReader {
    fun read(url: String): CompletableFuture<PublicResearchDocument>
}

/**
 * The research reader opens one cookie-disabled session for one audited HTTPS GET and closes it before
 * delivering the result. Research never receives a browser session or a caller-selected profile.
 */
class GuardedPublicResearchLookup(context: Context, audit: AuditDestination, private val access: PublicResearchAccess) {
    private val documents = ResearchDocuments(context, audit)
    private val rate = RateBudget(AndroidRateStore(context.applicationContext))

    fun newRun(): PublicResearchReader {
        val session = PublicResearchRecipeSession(access, rate, ResearchReadQueue { delay, action ->
            val task = worker.schedule(Runnable { action() }, delay, TimeUnit.MILLISECONDS)
            AutoCloseable { task.cancel(false) }
        }, ::readDeclared)
        return PublicResearchReader(session::read)
    }

    private fun readDeclared(route: PublicResearchReadRoute): CompletableFuture<PublicResearchDocument> {
        val document = route.url
        val guarded = documents.read(document, route.recipe.extraction.readySelector, route.recipe.extraction.waitMs,
            PublicResearchReadPermit(document, access))
        val result = guarded.thenApply { raw ->
            val uri = URI.create(document)
            val review = raw.getJSONArray("review")
            PublicResearchDocument(
                document,
                raw.getString("title").take(500),
                raw.getString("publicText").take(4_000),
                "${uri.scheme}://${uri.rawAuthority}",
                List(minOf(review.length(), 128)) { index ->
                    val element = review.getJSONObject(index)
                    val action = element.opt("formAction") as? String
                    ReviewElement(
                        element.getString("role"),
                        element.getString("name").take(240),
                        element.optString("type"),
                        element.optString("autocomplete"),
                        action?.let { runCatching { URI(it) }.getOrNull() },
                    )
                },
            )
        }
        result.whenComplete { _, _ -> if (result.isCancelled) guarded.cancel(false) }
        return result
    }

    private companion object {
        val worker = ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "Lemma research reads").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
    }
}
