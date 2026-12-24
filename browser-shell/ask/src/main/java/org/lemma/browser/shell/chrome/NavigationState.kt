// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

/** A foreground tab's session history. Gecko's indexes remain valid for history jumps. */
internal class NavigationState {
    data class Entry(val index: Int, val address: String, val title: String, val isHome: Boolean = false)

    var canGoBack = false
    var canGoForward = false
    var entries = emptyList<Entry>()
    var currentIndex = -1
    var hasNativeHome = false
    var atNativeHome = false
    private var firstCommittedAddress: String? = null
    val hasWebPage get() = firstCommittedAddress != null

    fun recordLocation(address: String) {
        if (firstCommittedAddress == null) firstCommittedAddress = address
    }

    fun canMove(back: Boolean): Boolean = when {
        atNativeHome -> !back && hasWebPage
        back -> canGoBack || hasNativeHome
        else -> canGoForward
    }

    fun list(back: Boolean, homeTitle: String): List<Entry> {
        val home = Entry(-1, "", homeTitle, isHome = true)
        if (atNativeHome) return if (back) emptyList() else entries
        return if (back) {
            entries.filter { it.index < currentIndex }.asReversed() +
                listOfNotNull(home.takeIf { hasNativeHome })
        } else {
            entries.filter { it.index > currentIndex }
        }
    }

    fun forwardJumpFromHome(liveAddress: String?): Entry? {
        if (!atNativeHome) return null
        val first = entries.firstOrNull() ?: firstCommittedAddress?.let { Entry(0, it, "") } ?: return null
        // Gecko reports Back availability with the live location. The indexed history snapshot
        // can still describe the previous document, including a previous visit to the same URL.
        val sameIndex = currentIndex == -1 || first.index == currentIndex
        return first.takeUnless { !canGoBack && sameIndex && it.address == liveAddress }
    }

    fun resetWebHistory() {
        entries = emptyList()
        currentIndex = -1
        canGoBack = false
        canGoForward = false
        firstCommittedAddress = null
    }
}

/** Accumulate distance in one direction so a small layout shift cannot toggle the toolbar. */
internal class ChromeScroll(private val threshold: Int) {
    private var position = 0
    val atTop: Boolean get() = position == 0
    private var travel = 0
    var scrollingDown: Boolean = false
        private set

    fun reset() {
        position = 0
        resetMovement()
    }

    fun resetMovement() {
        travel = 0
        scrollingDown = false
    }

    fun update(scrollY: Int, picture: Boolean = false): Boolean? {
        val next = scrollY.coerceAtLeast(0)
        val delta = next - position
        position = next
        // A capture scroll is not owner travel. Collapsing here resizes the bitmap and dismisses
        // the sheet. Keep the real position so the next owner gesture starts at the restored line.
        if (picture) {
            resetMovement()
            return null
        }
        if (next == 0) {
            travel = 0
            scrollingDown = false
            return false
        }
        if (delta == 0) return null
        if (scrollingDown != (delta > 0)) travel = 0
        scrollingDown = delta > 0
        travel += delta
        if (kotlin.math.abs(travel) < threshold) return null
        travel = 0
        return scrollingDown
    }
}
