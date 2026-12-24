// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.marks

import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.shell.companion.CompanionGecko
import org.lemma.browser.shell.companion.CompanionTab
import java.io.File
import java.util.concurrent.CompletableFuture

/** A local snapshot has exactly one operation ticket. The ticket and local findings never go to a recipient. */
internal class PenPage(val ticket: String, val boxes: List<PenBox>) {
    fun metadata(): String {
        val fields = JSONArray()
        for (box in boxes) {
            if (box.ownerOnly) continue
            fields.put(JSONObject().put("element_id", box.id).put("label", box.label)
                .put("kind", box.kind).put("required", box.required).put("filled", box.filled))
        }
        return JSONObject().put("untrusted", true).put("boxes", fields).toString()
    }

    companion object {
        fun read(reply: JSONObject): PenPage {
            val list = reply.getJSONArray("boxes")
            require(list.length() in 1..40)
            val boxes = List(list.length()) { index ->
                val field = list.getJSONObject(index)
                PenBox(field.getString("id"), field.getString("label"), field.getString("kind"),
                    field.getBoolean("required"), field.getBoolean("filled"), field.getBoolean("framed"),
                    field.getBoolean("secure"), field.getBoolean("checkedBefore"), field.getBoolean("reversed"),
                    field.getBoolean("future"), field.getBoolean("editable"))
            }
            return PenPage(reply.getString("ticket"), boxes)
        }
    }
}

internal class PenDocument(
    private val bridge: CompanionGecko, private val page: CompanionTab, private val given: () -> File?,
) {
    private val present = checkNotNull(bridge.document())
    fun current() = present()
    fun scan(): CompletableFuture<PenPage> =
        bridge.guide(page, "guide-map", JSONObject()).thenApply(PenPage::read)
    fun locate(scan: PenPage, box: PenBox) = bridge.guide(page, "guide-locate",
        JSONObject().put("ticket", scan.ticket).put("id", box.id))
    fun edit(scan: PenPage, tap: PenTap) = bridge.guide(page, "guide-edit",
        JSONObject().put("ticket", scan.ticket).put("id", tap.box.id)
            .put("edit", tap.action.name.lowercase()).put("words", tap.words)).thenApply { it.optBoolean("applied") }
    fun offeredPdf(): PenPdf? = if (present()) given()?.let(PenPdf::open) else null

    fun prove(scan: PenPage, box: PenBox, pdf: PenPdf): CompletableFuture<Boolean> {
        if (!present() || box.kind != "file" || !box.filled || !pdf.same(given())) {
            return CompletableFuture.completedFuture(false)
        }
        return bridge.guide(page, "guide-proof", pdf.proof(scan.ticket, box.id)).thenApply {
            it.optBoolean("same") && present() && pdf.same(given())
        }
    }

    fun release(scan: PenPage) {
        if (present()) bridge.guide(page, "guide-stop", JSONObject().put("ticket", scan.ticket))
    }
}
