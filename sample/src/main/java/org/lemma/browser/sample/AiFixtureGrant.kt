// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.lemma.browser.core.LookupPrototypeControl
import org.lemma.browser.core.LookupPrototypeGate
import org.lemma.browser.core.LookupPrototypeOpenResult
import org.lemma.browser.core.LookupPrototypeSession
import org.lemma.browser.core.LookupSessions

/** The foreground grant owns the attachment until Take back, tab retirement, or Stop. */
internal class AiFixtureGrant(val sessions: LookupSessions, private val stopLookup: () -> Unit) {
    private var control: LookupPrototypeControl? = null
    private var stopped = false
    val attached: Boolean get() = control != null

    fun attach(lease: LookupPrototypeSession, gate: LookupPrototypeGate) {
        if (stopped || control != null) return
        val acquired = lease.attachSyntheticControl(gate) ?: return
        if (stopped) acquired.close() else control = acquired
    }

    fun follow(): Boolean {
        if (control?.followSyntheticTarget() == true) return true
        takeBack()
        return false
    }

    fun takeBack() {
        val current = control
        control = null
        current?.close()
    }

    fun stop() {
        if (stopped) return
        stopped = true
        try {
            takeBack()
        } finally {
            stopLookup()
        }
    }
}

/** Open may report its result before the foreground panel receives the lease. */
internal class AiFixtureTab {
    var marker: String? = null
    private var result: LookupPrototypeOpenResult? = null
    private var listener: ((LookupPrototypeOpenResult) -> Unit)? = null
    val opened: Boolean get() = result == LookupPrototypeOpenResult.OPENED

    fun recordOpen(value: LookupPrototypeOpenResult) {
        if (result != null) return
        result = value
        val ready = listener
        listener = null
        ready?.invoke(value)
    }

    fun onOpen(ready: (LookupPrototypeOpenResult) -> Unit) {
        val known = result
        if (known == null) listener = ready else ready(known)
    }
}
