// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import org.json.JSONArray
import org.lemma.browser.agent.classify.ReviewElement

internal fun JSONArray?.provenanceReviewElements(): List<ReviewElement> {
    val rows = this ?: return emptyList()
    return (0 until minOf(rows.length(), 72)).mapNotNull { index ->
        val item = rows.optJSONObject(index) ?: return@mapNotNull null
        val role = item.optString("role").takeIf { it in setOf("button", "heading", "frame", "textbox") }
            ?: return@mapNotNull null
        ReviewElement(role, item.optString("name").take(120), item.optString("type").take(32),
            item.optString("autocomplete").take(80))
    }
}
