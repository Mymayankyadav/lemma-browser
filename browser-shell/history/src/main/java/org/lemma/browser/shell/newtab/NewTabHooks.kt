// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.newtab

class NewTabRow(val title: String, val subtitle: String? = null, val open: () -> Unit)

/** Returns the host's current Continue row on the UI thread, or null when it has no row. */
fun interface NewTabRowProvider {
    fun row(): NewTabRow?
}

/** Return null when the Reading list should be hidden, or its current unread count. */
class NewTabReadingList(val unreadCount: () -> Int?, val open: () -> Unit)

class NewTabPrivateLock(
    val enabled: () -> Boolean,
    val setEnabled: (Boolean) -> Unit,
    val unavailableReason: () -> String? = { null },
)

/** Optional host features for the native New Tab Page. Refresh by passing updated hooks to the shell. */
class NewTabHooks(
    val readingList: NewTabReadingList? = null,
    val rowProviders: List<NewTabRowProvider> = emptyList(),
    val voiceSearch: (() -> Unit)? = null,
    val openMiniBrowser: ((String) -> Unit)? = null,
    val privateTabLock: NewTabPrivateLock? = null,
)

internal enum class NewTabDestination { CURRENT_TAB, NEW_TAB, PRIVATE_TAB }

internal fun continueRows(
    privateMode: Boolean,
    readingList: () -> NewTabRow?,
    providers: List<NewTabRowProvider>,
): List<NewTabRow> {
    if (privateMode) return emptyList()
    return sequence {
        availableRow(readingList)?.let { yield(it) }
        providers.forEach { provider -> availableRow(provider::row)?.let { yield(it) } }
    }.take(3).toList()
}

private fun availableRow(read: () -> NewTabRow?): NewTabRow? = try {
    read()?.takeIf { it.title.isNotBlank() }
} catch (_: Exception) {
    null
}
