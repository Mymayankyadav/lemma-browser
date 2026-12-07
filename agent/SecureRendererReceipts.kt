// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import org.lemma.browser.securefill.SecureRendererTracker
import org.mozilla.gecko.EventDispatcher
import org.mozilla.gecko.util.BundleEventListener

/** Parent-process messages use a named dispatcher, which also queues early exit receipts. */
internal object SecureRendererReceipts {
    val tracker = SecureRendererTracker()
    private val listener = BundleEventListener { _, data, _ ->
        runCatching { data.getString("token") }.getOrNull()?.let(tracker::onExit)
    }

    init {
        EventDispatcher.byName("lemma.secure_fill").registerUiThreadListener(listener, "Lemma:SecureRendererExited")
    }
}
