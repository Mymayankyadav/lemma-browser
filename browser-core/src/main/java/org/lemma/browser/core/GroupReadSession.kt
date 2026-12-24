// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.content.Context
import java.util.UUID
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings

/** One isolated, anonymous page. It is never adopted by Personal, Drive or another reading. */
class GroupReadSession(context: Context) : AutoCloseable {
    private val runtime = BrowserRuntime.engine(context, BrowserProfile.Personal)
    private val contextId = "reading-" + UUID.randomUUID()
    private var closed = false
    val session = GeckoSession(GeckoSessionSettings.Builder().contextId(contextId)
        .useTrackingProtection(true).allowJavascript(false).build())

    init {
        try { session.open(runtime) } catch (failure: RuntimeException) {
            close()
            throw failure
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            if (session.isOpen) session.close()
        } finally {
            runtime.storageController.clearDataForSessionContext(contextId)
        }
    }
}
