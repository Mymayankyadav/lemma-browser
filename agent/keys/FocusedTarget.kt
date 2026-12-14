// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.keys

import org.json.JSONObject
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.StepTarget

/**
 * Converts focus evidence only when the existing live target decoder can bind
 * it to a real snapshot ref. An unbound, opaque, private or malformed response
 * is not permission to send keyboard input.
 */
internal object FocusedTarget {
    fun decode(
        data: JSONObject,
        parseTarget: (ElementRef, JSONObject) -> StepTarget?,
    ): StepTarget? {
        if (data.has("code") || data.opt("sensitive") != false ||
            data.opt("eligible") != true || data.opt("frameOrigin") != JSONObject.NULL
        ) return null
        val ref = data.opt("ref") as? String ?: return null
        val snapshot = data.opt("snapshot") as? String ?: return null
        return runCatching {
            val bound = ElementRef(snapshot, ref)
            parseTarget(bound, data)?.takeIf { it.ref == bound && !it.sensitive && it.previewComplete }
        }.getOrNull()
    }
}
