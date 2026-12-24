// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.watch

import org.json.JSONArray
import org.json.JSONObject

sealed interface ViewStepDecode {
    data class Valid(val step: ViewStep) : ViewStepDecode
    data class Refused(val reason: ViewRefusal) : ViewStepDecode
}

/** OS-L46's closed v2 wire format. A page-map ID is never interpreted as a selector. */
object ViewStepWire {
    fun decode(raw: JSONObject): ViewStepDecode = try {
        ViewStepDecode.Valid(parse(raw))
    } catch (refused: InvalidStep) {
        ViewStepDecode.Refused(refused.reason)
    }

    private fun parse(raw: JSONObject): ViewStep = when (raw.opt("kind")) {
        "guide" -> {
            raw.only("kind", "boxes")
            val entries = raw.array("boxes")
            if (entries.length() !in 1..40) refuse()
            val boxes = entries.entries { guideBox(obj(it)) }
            if (boxes.distinctBy { it.elementId }.size != boxes.size) refuse()
            ViewStep.Guide(boxes)
        }
        "say" -> {
            raw.only("kind", "text", "refs")
            val text = raw.text("text", 1, 4000)
            val refs = if (raw.has("refs")) raw.array("refs").entries { index ->
                obj(index).let { ref ->
                    ref.only("n", "element_id", "quote")
                    Reference(ref.integer("n", 1), ref.elementId(), ref.optionalText("quote", 200))
                }
            } else emptyList()
            ViewStep.Say(text, refs)
        }
        "annotate" -> {
            raw.only("kind", "marks")
            val marks = raw.array("marks")
            if (marks.length() > MAX_MARKS) refuse(ViewRefusal.TOO_MANY_MARKS)
            if (marks.length() == 0) refuse()
            ViewStep.Annotate(marks.entries { mark(obj(it)) })
        }
        "clear_marks" -> {
            raw.only("kind")
            ViewStep.ClearMarks
        }
        "scroll_to" -> {
            raw.only("kind", "element_id")
            ViewStep.ScrollTo(raw.elementId())
        }
        "highlight", "dim", "hide" -> {
            raw.only("kind", "element_ids", "reason")
            val ids = raw.array("element_ids")
            if (ids.length() > 50) refuse()
            val operation = WatchOperation.entries.first { it.wireName == raw.opt("kind") }
            ViewStep.Overlay(operation, ids.entries { id(opt(it)) }, raw.optionalText("reason", 80))
        }
        else -> refuse()
    }

    private fun JSONObject.plain(key: String, limit: Int): String =
        text(key, 1, limit).takeIf { validMarkLabel(it, limit) } ?: refuse(ViewRefusal.LABEL)

    private fun guideBox(raw: JSONObject): GuideBox {
        raw.only("element_id", "from", "title", "text", "words", "link")
        val from = GuideFrom.entries.firstOrNull { it.name.lowercase() == raw.opt("from") } ?: refuse()
        if ((from == GuideFrom.LEMMA) != raw.has("words")) refuse()
        val words = if (raw.has("words")) raw.plain("words", 2000) else null
        val link = if (raw.has("link")) {
            val item = raw.optJSONObject("link") ?: refuse()
            item.only("label", "tab_ref", "url", "seek_seconds")
            if (item.has("tab_ref") == item.has("url")) refuse()
            val tab = item.optionalText("tab_ref", 128)
            if (tab != null && !Regex("[A-Za-z0-9][A-Za-z0-9_.:-]{0,127}").matches(tab)) refuse()
            val address = item.optionalText("url", 2048)
            if (address != null) {
                val uri = runCatching { java.net.URI(address) }.getOrNull() ?: refuse()
                if (uri.host == null || uri.rawUserInfo != null || uri.scheme !in setOf("http", "https")) refuse()
            }
            GuideLink(item.plain("label", 40), tab, address,
                if (item.has("seek_seconds")) item.integer("seek_seconds", 0) else null)
        } else null
        return GuideBox(raw.elementId(), from, raw.plain("title", 60), raw.plain("text", 200), words, link)
    }

    private fun mark(raw: JSONObject): PageMark {
        raw.only("type", "target", "n", "label")
        val type = MarkType.entries.firstOrNull { it.name.lowercase() == raw.opt("type") } ?: refuse()
        val target = raw.optJSONObject("target") ?: refuse()
        val anchor = if (target.has("element_id")) {
            target.only("element_id")
            MarkTarget.Element(target.elementId())
        } else {
            target.only("capture_id", "rect")
            val id = target.text("capture_id", 36, 36)
            if (!captureUuid.matches(id)) refuse()
            val rect = target.optJSONObject("rect") ?: refuse()
            rect.only("x", "y", "w", "h")
            MarkTarget.Capture(id, CaptureRect(rect.integer("x", 0), rect.integer("y", 0),
                rect.integer("w", 0), rect.integer("h", 0)))
        }
        val number = if (raw.has("n")) raw.integer("n", 1) else null
        val label = if (raw.has("label")) raw.opt("label") as? String ?: refuse(ViewRefusal.LABEL) else null
        return PageMark(type, anchor, number, label).also { it.refusal()?.let(::refuse) }
    }

    private fun JSONObject.only(vararg keys: String) {
        if (keys().asSequence().any { it !in keys }) refuse()
    }
    private fun JSONObject.array(key: String): JSONArray = optJSONArray(key) ?: refuse()
    private fun JSONArray.obj(index: Int): JSONObject = optJSONObject(index) ?: refuse()
    private inline fun <T> JSONArray.entries(block: JSONArray.(Int) -> T): List<T> = List(length()) { block(it) }

    private fun JSONObject.integer(key: String, minimum: Int): Int {
        val value = (opt(key) as? Number)?.toDouble() ?: refuse()
        if (value !in minimum.toDouble()..Int.MAX_VALUE.toDouble() || value != value.toInt().toDouble()) refuse()
        return value.toInt()
    }

    private fun JSONObject.text(key: String, minimum: Int, maximum: Int): String {
        val value = opt(key) as? String ?: refuse()
        return value.takeIf { it.scalarCount() in minimum..maximum } ?: refuse()
    }

    private fun JSONObject.optionalText(key: String, maximum: Int): String? =
        if (has(key)) text(key, 0, maximum) else null

    private fun JSONObject.elementId() = id(opt("element_id"))

    private fun id(value: Any?): String =
        (value as? String)?.takeIf(pageMapElementId::matches) ?: refuse()

    private fun refuse(reason: ViewRefusal = ViewRefusal.REGION): Nothing = throw InvalidStep(reason)

    private class InvalidStep(val reason: ViewRefusal) : IllegalArgumentException()
}
