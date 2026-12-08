// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

/** Retire all pending icon bytes when a document navigates, closes, or its Private tray locks. */
internal class TabIconEpoch {
    private var sequence = 0
    private var pending: Int? = null
    fun next(): Int = (++sequence).also { pending = it }
    fun cancel() { pending = null }
    fun accepts(epoch: Int): Boolean = pending == epoch
}
