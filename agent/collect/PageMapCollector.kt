// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.collect

import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.MappedPage
import org.lemma.browser.agent.PageRead
import org.lemma.browser.agent.PageScope
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.CompletionStage

/** Pass the active Drive seat's audited read function and the app's ResultSink adapter. */
fun pageMapCollector(
    read: (PageRead) -> CompletionStage<MappedPage>,
    isAvailable: () -> Boolean,
    audit: CollectionAudit,
    sink: CollectionDraftSink,
): Collector = Collector({ ref ->
    // Item reads rotate the B12 snapshot cache. Rebind the stable ref in the same document
    // so a long collection does not evict the snapshot it needs to finish.
    read(PageRead(scope = PageScope.PAGE)).thenCompose { current ->
        check(isAvailable()) { "The collection session is unavailable" }
        val data = current.data
        check(data.opt("untrusted") == true && data.optString("scope") == "page")
        val currentRef = ElementRef(data.getString("id"), ref.ref)
        check(currentRef.snapshotId.substringBefore(':') == ref.snapshotId.substringBefore(':')) {
            "The collection item belongs to another document"
        }
        read(PageRead(scope = PageScope.ELEMENT, element = currentRef.ref, snapshot = currentRef.snapshotId))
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
}, isAvailable, audit, sink)
