// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import android.content.Context
import org.lemma.browser.agent.classify.ReviewElement
import org.lemma.browser.guard.AuditDestination
import org.lemma.browser.guard.ResearchDocuments
import java.net.URI
import java.util.concurrent.CompletableFuture

data class PublicResearchDocument(
    val url: String,
    val title: String,
    val publicText: String,
    val favicon: String? = null,
    val elements: List<ReviewElement> = emptyList(),
)

/**
 * The research reader opens one cookie-disabled session for one audited HTTPS GET and closes it before
 * delivering the result. Research never receives a browser session or a caller-selected profile.
 */
class GuardedPublicResearchLookup(context: Context, audit: AuditDestination, private val access: PublicResearchAccess) {
    private val documents = ResearchDocuments(context, audit)

    fun read(url: String): CompletableFuture<PublicResearchDocument> {
        val document = requireNotNull(access.sourceUrl(url)) { "Source URL is outside research policy" }
        val guarded = access.read(document, documents::read)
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
}
