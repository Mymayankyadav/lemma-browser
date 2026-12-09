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

/** Match the switcher's order even when group members were created apart in the saved tab list. */
internal fun groupedTabOrder(tabs: List<ManualTab>, groupMembers: Set<String>? = null): List<ManualTab> = buildList {
    val rendered = mutableSetOf<String>()
    for (tab in tabs) {
        val group = tab.groupId.takeUnless { tab.pinned || (groupMembers != null && tab.id !in groupMembers) }
        if (group == null) add(tab)
        else if (rendered.add(group)) addAll(tabs.filter {
            !it.pinned && it.groupId == group && (groupMembers == null || it.id in groupMembers)
        })
    }
}

/** Group cards include the visible members, including the tabs displayed in the pinned section. */
internal fun visibleTabGroups(
    groups: List<TabGroup>,
    active: List<ManualTab>,
    all: List<ManualTab>,
): Map<TabGroup, List<ManualTab>> {
    val visible = all.filter(ManualTab::pinned) + active
    return groups.mapNotNull { group ->
        val members = visible.filter { it.groupId == group.id }
        if (members.isNotEmpty() || all.none { it.groupId == group.id }) group to members else null
    }.toMap()
}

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
