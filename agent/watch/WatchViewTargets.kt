// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.watch

import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.agent.ElementRef

/** The projection of BF4's current result snapshot, in page CSS coordinates. */
data class WatchViewTargets(val viewport: PageBox, val elements: Map<String, ViewPageElement>) {
    internal companion object {
        fun decode(data: JSONObject): WatchViewTargets {
            val snapshot = data.getString("snapshot")
            val viewport = box(data.getJSONArray("view_bounds"))
            val items = data.getJSONArray("items")
            val elements = buildMap {
                for (index in 0 until items.length()) {
                    val item = items.getJSONObject(index)
                    val ref = ElementRef(snapshot, item.getString("ref"))
                    val id = "pm:watch:" + ref.snapshotId + ":" + ref.ref
                    val bounds = box(item.getJSONArray("bounds"))
                    require(pageMapElementId.matches(id) && viewport.contains(bounds))
                    require(put(id, ViewPageElement(bounds, item.getString("name"),
                        watchItem = WatchItemAnchor(ref.snapshotId, ref.ref))) == null)
                }
            }
            return WatchViewTargets(viewport, elements)
        }

        private fun box(source: JSONArray): PageBox {
            require(source.length() == 4)
            return PageBox(source.getDouble(0), source.getDouble(1), source.getDouble(2), source.getDouble(3))
                .also { require(it.valid) }
        }
    }
}
