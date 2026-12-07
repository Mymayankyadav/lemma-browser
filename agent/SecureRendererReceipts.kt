// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import android.os.Handler
import android.os.Looper
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import org.lemma.browser.securefill.SecureRendererDeaths
import org.lemma.browser.securefill.SecureRendererTracker
import org.mozilla.gecko.EventDispatcher
import org.mozilla.gecko.util.BundleEventListener

/** Parent-process messages use a named dispatcher, which also queues early exit receipts. */
internal object SecureRendererReceipts {
    val tracker = SecureRendererTracker()
    private val handler = Handler(Looper.getMainLooper())
    private val deaths = SecureRendererDeaths(tracker, { pid ->
        // Signal zero sends nothing. Only ESRCH proves absence; permissions or
        // any other error cannot retire a process that may still run page code.
        try {
            Os.kill(pid, 0)
            false
        } catch (failure: ErrnoException) {
            failure.errno == OsConstants.ESRCH
        }
    }, { task -> handler.postDelayed({ task() }, 25) })
    private val listener = BundleEventListener { _, data, _ ->
        val token = runCatching { data.getString("token") }.getOrNull()
        val pid = runCatching { data.getInt("pid") }.getOrDefault(-1)
        if (token != null) deaths.onShutdown(token, pid)
    }

    init {
        EventDispatcher.byName("lemma.secure_fill").registerUiThreadListener(listener, "Lemma:SecureRendererRetiring")
    }
}
