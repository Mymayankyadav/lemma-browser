// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

enum class TabGroupColour { PINK, ORANGE, YELLOW, GREEN, TEAL, BLUE, PURPLE, GREY }

data class TabGroup(
    val id: String,
    val name: String,
    val colour: TabGroupColour,
    val badge: String? = null,
    val collapsed: Boolean = true,
)

/** The foreground personal tab host exposes this API on the UI thread. */
class TabGroups internal constructor(private val createGroup: (String, TabGroupColour, String?) -> TabGroup) {
    @JvmOverloads
    fun create(name: String, colour: TabGroupColour, badge: String? = null): TabGroup =
        createGroup(name, colour, badge)
}

internal class TabDragDwell {
    private var target: String? = null
    private var since = 0L
    private var fired = false

    fun hover(targetId: String?, nowMillis: Long): Boolean {
        if (targetId != target) {
            target = targetId
            since = nowMillis
            fired = false
        }
        if (targetId == null || fired || nowMillis - since < GROUP_DWELL_MILLIS) return false
        fired = true
        return true
    }

    companion object {
        const val GROUP_DWELL_MILLIS = 500L
    }
}
