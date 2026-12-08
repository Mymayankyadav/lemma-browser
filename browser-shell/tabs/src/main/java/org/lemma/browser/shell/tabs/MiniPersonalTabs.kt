// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.tabs

/** A tab's session is moved between rendering surfaces on the UI thread. */
interface TabSessionView<S : Any> {
    val session: S?
    fun releaseSession(): S?
    fun setSession(session: S)
}

enum class TabSessionKind { PERSONAL, PRIVATE, DRIVE, AI, OTHER }

data class MiniPersonalTab<S : Any>(val id: String, val session: S, val fullView: TabSessionView<S>)

sealed interface MiniTabOpenResult<out S : Any> {
    data class Opened<S : Any>(val tab: MiniPersonalTab<S>, val evicted: MiniPersonalTab<S>?) : MiniTabOpenResult<S>
    data class Refused(val kind: TabSessionKind) : MiniTabOpenResult<Nothing>
}

/** Supplies the window badge slot for ordinary Personal tabs in the tab switcher. */
fun interface TabBadgeProvider {
    fun hasWindowBadge(tabId: String): Boolean
}

/**
 * Membership in a single mini window. The host continues to own each tab and its full view.
 * Only the selected tab renders in [miniView]. Each inactive tab retains its session in its full view.
 */
class MiniPersonalTabs<S : Any> internal constructor(
    private val miniView: TabSessionView<S>,
    private val classify: (S) -> TabSessionKind,
) : TabBadgeProvider {
    private val members = linkedMapOf<String, MiniPersonalTab<S>>()

    val tabs: List<MiniPersonalTab<S>> get() = members.values.toList()
    var selected: MiniPersonalTab<S>? = null
        private set

    init {
        require(miniView.session == null) { "The mini browser view must start empty" }
    }

    override fun hasWindowBadge(tabId: String): Boolean = tabId in members

    fun sessionKind(tab: MiniPersonalTab<S>): TabSessionKind = classify(tab.session)

    fun open(tab: MiniPersonalTab<S>): MiniTabOpenResult<S> {
        val kind = sessionKind(tab)
        if (kind != TabSessionKind.PERSONAL) return MiniTabOpenResult.Refused(kind)
        val existing = members[tab.id]
        if (existing != null) {
            require(existing.session === tab.session) { "This tab ID already belongs to another session" }
            switchTo(existing)
            return MiniTabOpenResult.Opened(existing, null)
        }
        require(members.values.none { it.session === tab.session }) { "This session already belongs to a mini tab" }
        switchTo(tab)
        val evicted = if (members.size == MAX_MINI_TABS) members.remove(members.keys.first()) else null
        members[tab.id] = tab
        return MiniTabOpenResult.Opened(tab, evicted)
    }

    fun select(id: String): Boolean {
        val tab = members[id] ?: return false
        switchTo(tab)
        return true
    }

    /** Returns the original tab and view for the host to display in the full browser. */
    fun moveToFull(id: String): MiniPersonalTab<S>? {
        val tab = members[id] ?: return null
        if (selected === tab) switchTo(members.values.lastOrNull { it !== tab })
        return members.remove(id)
    }

    /** Return live sessions before the host disposes of this window or closes its full pages. */
    fun returnAllToFull(): List<MiniPersonalTab<S>> {
        switchTo(null)
        return tabs.also { members.clear() }
    }

    private fun switchTo(next: MiniPersonalTab<S>?) {
        val previous = selected
        if (previous === next) return
        if (next != null) check(next.fullView.session === next.session) { "The full view no longer owns this tab" }

        previous?.let { transfer(it.session, miniView, it.fullView) }
        try {
            next?.let { transfer(it.session, it.fullView, miniView) }
        } catch (failure: RuntimeException) {
            if (previous != null) {
                try {
                    transfer(previous.session, previous.fullView, miniView)
                } catch (recoveryFailure: RuntimeException) {
                    failure.addSuppressed(recoveryFailure)
                }
            }
            throw failure
        }
        selected = next
    }

    private fun transfer(session: S, from: TabSessionView<S>, to: TabSessionView<S>) {
        check(from.session === session && to.session == null) { "The tab's views are unavailable for transfer" }
        try {
            check(from.releaseSession() === session) { "The source view released a different session" }
            to.setSession(session)
            check(to.session === session) { "The destination view did not attach the session" }
        } catch (failure: RuntimeException) {
            try {
                if (to.session === session) to.releaseSession()
                if (from.session == null) from.setSession(session)
            } catch (recoveryFailure: RuntimeException) {
                failure.addSuppressed(recoveryFailure)
            }
            throw failure
        }
    }

    companion object {
        const val MAX_MINI_TABS = 5
    }
}
