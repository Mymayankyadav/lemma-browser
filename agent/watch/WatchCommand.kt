// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.watch

import org.lemma.browser.agent.ElementRef
import org.json.JSONArray
import org.json.JSONObject

enum class WatchOperation(val wireName: String) {
    HIDE("hide"), DIM("dim"), HIGHLIGHT("highlight"), REORDER("reorder"),
}

enum class ResultsSite(val wireName: String) { YOUTUBE("youtube"), AMAZON("amazon"), GOOGLE("google") }
enum class FilterField(val wireName: String) { KIND("kind"), TITLE("title"), SOURCE("source") }
enum class FilterEffect(val wireName: String) { HIDE("hide"), DIM("dim"), HIGHLIGHT("highlight") }

data class SavedWatchFilter(
    val site: ResultsSite,
    val field: FilterField,
    val contains: String,
    val effect: FilterEffect,
) {
    init { require(contains.isNotBlank() && contains.length <= 80 && contains.none(Char::isISOControl)) }

    internal fun toJson() = JSONObject().put("site", site.wireName).put("field", field.wireName)
        .put("contains", contains).put("effect", effect.wireName)
}

class WatchCommand(val operation: WatchOperation, val snapshot: String, refs: List<String>) {
    val items: List<ElementRef>

    init {
        require(refs.size in 1..100 && refs.distinct().size == refs.size)
        items = refs.map { ElementRef(snapshot, it) }
    }

    internal fun toJson() = JSONObject().put("op", operation.wireName).put("snapshot", snapshot)
        .put("items", JSONArray(items.map(ElementRef::ref)))

    companion object {
        fun parse(raw: JSONObject): WatchCommand {
            require(raw.keys().asSequence().toSet() == setOf("op", "snapshot", "items"))
            val op = WatchOperation.entries.singleOrNull { it.wireName == raw.opt("op") }
            requireNotNull(op) { "Watch accepts hide, dim, highlight and reorder" }
            val snapshot = raw.opt("snapshot") as? String ?: throw IllegalArgumentException("Missing Watch snapshot")
            val refs = raw.optJSONArray("items") ?: throw IllegalArgumentException("Missing Watch item refs")
            require(refs.length() in 1..100)
            return WatchCommand(op, snapshot, List(refs.length()) { index ->
                refs.opt(index) as? String ?: throw IllegalArgumentException("Invalid item ref")
            })
        }
    }
}
