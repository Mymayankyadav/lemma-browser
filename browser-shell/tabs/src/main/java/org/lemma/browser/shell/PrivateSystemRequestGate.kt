// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

/** Holds a single platform result while Private is masked; it owns no Android UI or durable state. */
internal class PrivateSystemRequestGate<Owner : Any, Payload>(
    val owner: Owner,
    private val forward: (Boolean, Payload?) -> Unit,
) {
    private data class Result<T>(val accepted: Boolean, val payload: T?)
    private var result: Result<Payload>? = null
    var retainsOwner = true
        private set

    fun receive(accepted: Boolean, payload: Payload?) {
        if (!retainsOwner) {
            // The original canceled-result path deletes staged uploads, including late results.
            forward(false, payload)
            return
        }
        result = Result(accepted, payload)
    }

    fun release(currentOwner: Owner?, canPresent: Boolean) {
        if (!retainsOwner || !canPresent || currentOwner !== owner) return
        val ready = result ?: return
        // ResultReceiver posts to a Handler. A new lock must cancel the owner's request even
        // between this send and that queued callback, so retire retention synchronously first.
        retainsOwner = false
        result = null
        forward(ready.accepted, ready.payload)
    }

    fun cancel() {
        retainsOwner = false
        val ready = result
        result = null
        if (ready != null) forward(false, ready.payload)
    }
}
