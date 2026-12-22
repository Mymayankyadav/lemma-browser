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
    currentPage: (String?) -> CollectionPage?,
    isAvailable: () -> Boolean,
    audit: CollectionAudit,
    sink: CollectionDraftSink,
): Collector = Collector({ ref ->
    ref.readElement(read, isAvailable).thenApply {
        val data = it.data
        check(data.opt("untrusted") == true && data.optString("scope") == "element" &&
            data.opt("sinceLast") == JSONObject.NULL && data.opt("truncated") == false
        ) { "A complete redacted item map is required" }
        val elements = data.getJSONArray("elements")
        val documentUrl = URI(data.getString("url"))
        check(documentUrl.scheme in setOf("https", "http") && documentUrl.host != null && documentUrl.rawUserInfo == null)
        ItemSnapshot(documentUrl, data.getString("id"), data.getString("element"), List(elements.length()) { index ->
            val row = elements.getJSONObject(index)
            itemElement(row)
        })
    }
}, isAvailable, audit, sink, currentPage, { page, items ->
    val selection = checkNotNull(page.selection) { "The selected page map is no longer available" }
    check(items.all { ref -> ref.snapshotId == selection.id && selection.entries.any { it.ref == ref.ref } }) {
        "The item was not present in the selected page map"
    }
    val scope = PageScope.entries.single { it.wireName == selection.scope }
    val refreshed = if (scope == PageScope.ELEMENT) {
        // Collecting the rows can evict the snapshot that first published the list anchor.
        val anchor = ElementRef(selection.id, checkNotNull(selection.element))
        anchor.readElement(read, isAvailable)
    } else read(PageRead(scope))
    refreshed.thenApply { current ->
        check(isAvailable() && selection.matches(collectionSelection(current.data))) { "The selected results changed" }
    }
})

private fun ElementRef.readElement(
    read: (PageRead) -> CompletionStage<MappedPage>,
    isAvailable: () -> Boolean,
): CompletionStage<MappedPage> =
    // A full map can truncate before an item on screen. Rebind against the viewport first.
    read(PageRead(scope = PageScope.VIEWPORT)).thenCompose { visible ->
        check(isAvailable()) { "The collection session is unavailable" }
        val viewportSnapshot = visible.snapshotContaining(this, PageScope.VIEWPORT)
        if (viewportSnapshot != null) CompletableFuture.completedFuture(viewportSnapshot)
        else read(PageRead(scope = PageScope.PAGE)).thenApply { full ->
            full.snapshotContaining(this, PageScope.PAGE) ?: snapshotId
        }
    }.thenCompose { snapshot ->
        check(isAvailable()) { "The collection session is unavailable" }
        read(PageRead(scope = PageScope.ELEMENT, element = ref, snapshot = snapshot))
    }

/** Only the native seat calls this, after successful guard validation and read audit. */
internal fun captureCollectionPage(identity: Any, data: JSONObject) = CollectionPage(identity, collectionSelection(data))

private fun collectionSelection(data: JSONObject): CollectionSelection {
    check(data.opt("untrusted") == true && data.opt("sinceLast") == JSONObject.NULL)
    val scope = data.getString("scope")
    check(scope in setOf("page", "viewport", "element"))
    val elements = data.getJSONArray("elements")
    return CollectionSelection(data.getString("id"), scope, data.opt("element") as? String, List(elements.length()) { index ->
        val entry = elements.getJSONObject(index)
        itemElement(entry)
    })
}

/** A result that answers a tap by itself is a `clickable` in the map. `container` still says which kind of result it is. */
private fun itemElement(entry: JSONObject) = ItemElement(entry.getString("ref"),
    entry.optString("container").ifEmpty { entry.getString("role") }, entry.getString("name"), entry.opt("href") as? String)

private fun MappedPage.snapshotContaining(ref: ElementRef, scope: PageScope): String? {
    check(data.opt("untrusted") == true && data.optString("scope") == scope.wireName && data.opt("sinceLast") == JSONObject.NULL)
    val current = ElementRef(data.getString("id"), ref.ref)
    check(current.snapshotId.substringBefore(':') == ref.snapshotId.substringBefore(':')) {
        "The collection item belongs to another document"
    }
    val elements = data.getJSONArray("elements")
    return current.snapshotId.takeIf { (0 until elements.length()).any { elements.getJSONObject(it).opt("ref") == ref.ref } }
}
