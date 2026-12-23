// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import org.junit.Assert.*
import org.junit.Test

class LineSettingsIndexTest {
    private val ready = SettingRow("Ready", { "High" }, listOf("custom"), checked = { true })
    private val other = SettingRow("Ready", { "Low" })
    private val link = SettingRow("Host link", { "Details" })
    private val later = SettingRow("Later", { "New" })
    private val inputs = listOf(SettingGroup("Basics", listOf(ready, link)), SettingGroup("Sites", listOf(other, later)))
    private val sections = listOf(
        LineSettingsIndex.Section("Quick", false, listOf("Absent" to "No", "Ready" to "First")),
        LineSettingsIndex.Section("Extra", true, listOf("Later" to "Last")),
    )
    private val index = LineSettingsIndex(inputs, sections, "Rest")

    @Test fun everyRowHasExactlyOnePlaceWithOriginalActionsAndFallbackOrder() {
        val original = inputs.flatMap { it.rows }
        val displayed = index.groups.flatMap { it.items }.map { it.row }
        assertEquals(original.size, displayed.size)
        original.forEach { entry -> assertEquals(1, displayed.count { it === entry }) }
        assertEquals(listOf(link, other), index.groups.last().items.map { it.row })
        assertTrue(checkNotNull(displayed.first().checked).invoke())
        assertEquals(original.size, index.find("").sumOf { it.items.size })
    }

    @Test fun phoneHidesPositionFromTheListButNotFromSearch() {
        val labels = setOf("Later")
        fun listed(phone: Boolean) = index.listed(true, phone, labels).flatMap { it.items }.map { it.row }
        assertFalse(later in listed(true))
        assertTrue(later in listed(false))
        assertSame(later, index.find("later").single().items.single().row)
    }

    @Test fun searchFindsOldAndNewNamesOriginalGroupsValuesAndKeywords() {
        fun find(text: String) = index.find(text).flatMap { it.items }.map { it.row }
        assertEquals(listOf(ready), find("first"))
        assertEquals(listOf(ready), find("bas hi custom"))
        assertEquals(listOf(ready, other), find("ready"))
        assertEquals(listOf(other), find("sites low"))
        assertEquals(listOf(later), find("sites last"))
        assertTrue(find("absent").isEmpty())
    }
}
