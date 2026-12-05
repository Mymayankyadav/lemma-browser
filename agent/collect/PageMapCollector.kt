// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.collect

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
    read(PageRead(scope = PageScope.ELEMENT, element = ref.ref, snapshot = ref.snapshotId)).thenApply {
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
