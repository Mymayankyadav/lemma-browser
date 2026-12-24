// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.lemma.browser.shell.profiles.TabProfile
import org.lemma.browser.shell.profiles.TabProfileKind

/** Opaque live handles and display labels for an owner picker. No session, address or lookup method is exposed. */
data class ReadingPage(val handle: String, val title: String)

data class ReadingGroup(val id: String, val name: String, val colour: TabGroupColour, val pages: List<ReadingPage>)

fun ManualTabView.personalReadingGroups(): List<ReadingGroup> = ownerReadingGroups()

internal fun TabSnapshot.readingLabels(
    privateMode: Boolean, eligible: (String) -> Boolean, untitled: String,
): List<ReadingGroup> {
    if (privateMode || switchRecovery != null) return emptyList()
    return groups.mapNotNull { group ->
        val members = tabs.filter { it.groupId == group.id }
        if (members.isEmpty() || members.any { !eligible(it.id) }) return@mapNotNull null
        val labels = members.map { page ->
            val title = page.title.trim().takeIf {
                it.isNotBlank() && it != page.address && !it.contains("://") && !it.startsWith("data:", true)
            }
            ReadingPage(page.id, title ?: untitled)
        }
        ReadingGroup(group.id, group.name, group.colour, labels)
    }
}

internal fun personalOpeners(profiles: Map<String, TabProfile>, privateMode: Boolean): Map<String, String> {
    if (privateMode) return emptyMap()
    val personal = profiles.filterValues { it.kind == TabProfileKind.PERSONAL }
    val ids = personal.entries.associate { (id, profile) -> (profile.ref to profile.version) to id }
    return buildMap {
        personal.forEach { (id, profile) ->
            val parent = profile.openerRef
            val version = profile.openerVersion
            if (parent != null && version != null) {
                ids[parent to version]?.takeUnless { it == id }?.let { put(id, it) }
            }
        }
    }
}
