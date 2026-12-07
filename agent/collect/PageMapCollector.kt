// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.collect

import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.MappedPage
import org.lemma.browser.agent.PageRead
import org.lemma.browser.agent.PageScope
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

/** Pass the active Drive seat's audited read, native collectionPage identity, and the app's ResultSink adapter. */
fun pageMapCollector(
    read: (PageRead) -> CompletionStage<MappedPage>,
    currentPage: () -> CollectionPage?,
    isAvailable: () -> Boolean,
    audit: CollectionAudit,
    sink: CollectionDraftSink,
): Collector = Collector({ ref ->
    // A full map can truncate before an item on screen. Rebind against the viewport first.
    read(PageRead(scope = PageScope.VIEWPORT)).thenCompose { visible ->
        check(isAvailable()) { "The collection session is unavailable" }
        val viewportSnapshot = visible.snapshotContaining(ref, PageScope.VIEWPORT)
        if (viewportSnapshot != null) CompletableFuture.completedFuture(viewportSnapshot)
        else read(PageRead(scope = PageScope.PAGE)).thenApply { full ->
            full.snapshotContaining(ref, PageScope.PAGE) ?: ref.snapshotId
        }
    }.thenCompose { snapshot ->
        check(isAvailable()) { "The collection session is unavailable" }
        read(PageRead(scope = PageScope.ELEMENT, element = ref.ref, snapshot = snapshot))
    }.thenApply {
        val data = it.data
        check(data.opt("untrusted") == true && data.optString("scope") == "element" &&
            data.opt("sinceLast") == JSONObject.NULL && data.opt("truncated") == false
        ) { "A complete redacted item map is required" }
        val elements = data.getJSONArray("elements")
        val documentUrl = URI(data.getString("url"))
        check(documentUrl.scheme in setOf("https", "http") && documentUrl.host != null && documentUrl.rawUserInfo == null)
        ItemSnapshot(documentUrl, data.getString("id"), data.getString("element"), List(elements.length()) { index ->
            val row = elements.getJSONObject(index)
            ItemElement(row.getString("ref"), row.getString("role"), row.getString("name"), row.opt("href") as? String)
        })
    }
}, isAvailable, audit, sink, currentPage)

private fun MappedPage.snapshotContaining(ref: ElementRef, scope: PageScope): String? {
    check(data.opt("untrusted") == true && data.optString("scope") == scope.wireName && data.opt("sinceLast") == JSONObject.NULL)
    val current = ElementRef(data.getString("id"), ref.ref)
    check(current.snapshotId.substringBefore(':') == ref.snapshotId.substringBefore(':')) {
        "The collection item belongs to another document"
    }
    val elements = data.getJSONArray("elements")
    return current.snapshotId.takeIf { (0 until elements.length()).any { elements.getJSONObject(it).opt("ref") == ref.ref } }
}
