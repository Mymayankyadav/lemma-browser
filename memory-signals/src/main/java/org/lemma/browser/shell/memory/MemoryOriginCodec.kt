// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.memory

import org.json.JSONArray
import org.json.JSONObject

/** Additive local snapshot field. Old snapshots have no source or invented date. */
internal object MemoryOriginCodec {
    fun write(origins: Map<String, MemoryOrigin>): JSONArray = JSONArray(origins.map { (id, origin) ->
        JSONObject().put("id", id).put("recordedAt", origin.recordedAt).put("pages", origin.pageCount)
            .put("title", origin.title).put("address", origin.address)
            .put("visits", JSONArray(origin.visits.map { visit ->
                JSONObject().put("id", visit.id).put("at", visit.at)
                    .put("title", visit.title).put("address", visit.address)
            }))
    })

    fun read(rows: JSONArray?): Map<String, MemoryOrigin> {
        if (rows == null) return emptyMap()
        return buildMap {
            for (index in 0 until rows.length()) {
                val row = rows.getJSONObject(index)
                val visits = row.getJSONArray("visits")
                val sources = (0 until visits.length()).map {
                    visits.getJSONObject(it).let { visit -> MemorySourceVisit(visit.getString("id"), visit.getLong("at"),
                        visit.optionalString("title"), visit.optionalString("address")) }
                }
                put(row.getString("id"), MemoryOrigin(row.getLong("recordedAt"), row.getInt("pages"),
                    row.optionalString("title"), row.optionalString("address"), sources))
            }
        }
    }

    private fun JSONObject.optionalString(key: String): String? = if (isNull(key)) null else getString(key)
}
