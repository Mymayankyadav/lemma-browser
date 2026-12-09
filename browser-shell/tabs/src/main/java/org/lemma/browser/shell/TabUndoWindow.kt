// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

/** The deadline keeps running while a Private lock masks the snackbar and its retained page. */
internal class TabUndoWindow<T>(private val now: () -> Long) {
    private var value: T? = null
    private var deadline = 0L
    val retained: T? get() = value?.takeIf { now() < deadline }
    fun visible(locked: Boolean): T? = retained.takeUnless { locked }
    fun offer(value: T, durationMillis: Long) {
        this.value = value
        deadline = now() + durationMillis
    }
    fun clear() { value = null }
}
