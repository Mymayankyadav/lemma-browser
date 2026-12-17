// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import org.lemma.browser.core.retireWithDocument
import org.mozilla.geckoview.WebExtension

/** Separate from the owner's UI work. Cancelling that work must leave the drain queue intact. */
internal fun sessionPortDrain(handler: Handler = Handler(Looper.getMainLooper())) =
    PortDrain<WebExtension.Port>({ task, delay -> handler.postDelayed(task, delay) })

/** Keep the tracked port pending even if its peer has already queued its disconnect. */
internal fun WebExtension.Port.retireWithSession(drain: PortDrain<WebExtension.Port>) {
    retireWithDocument(drain::disconnecting)
    try {
        postMessage(JSONObject().put("action", "close-port"))
    } catch (_: IllegalStateException) {
        // The request raced pagehide. Only the callback or the existing timeout can release it.
    }
}
