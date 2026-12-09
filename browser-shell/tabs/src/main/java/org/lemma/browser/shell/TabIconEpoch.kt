// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.io.IOException

/** Optional icon setup follows the same recoverable startup path as opening a browser page. */
internal fun startIconReader(start: () -> Unit, fallback: () -> Unit) {
    try {
        start()
    } catch (_: IOException) {
        fallback()
    } catch (_: IllegalStateException) {
        fallback()
    }
}

/** Retire all pending icon bytes when a document navigates, closes, or its Private tray locks. */
internal class TabIconEpoch {
    private var sequence = 0
    private var pending: Int? = null
    fun next(): Int = (++sequence).also { pending = it }
    fun cancel() { pending = null }
    fun accepts(epoch: Int): Boolean = pending == epoch
}
