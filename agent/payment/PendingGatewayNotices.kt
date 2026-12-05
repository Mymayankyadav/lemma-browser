// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.payment

/** A webRequest denial can arrive before the corresponding Gecko tab identifies itself. */
internal class PendingGatewayNotices {
    private val tabs = mutableSetOf<Int>()

    fun remember(tabId: Int): Boolean = tabId in tabs || tabs.size < MAX_PENDING && tabs.add(tabId)

    fun take(tabId: Int): Boolean = tabs.remove(tabId)

    fun clear() = tabs.clear()

    private companion object {
        const val MAX_PENDING = 32
    }
}
