// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.window

import java.io.Serializable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.core.shownTitle

class B60SharedTabsTest {
    private val a = SharedTabKey("tab-11", 1)
    private val b = SharedTabKey("tab-12", 3)

    @Test fun `titles need an unlocked window and a window in front that asked`() {
        fun titles(locked: Boolean, asked: Boolean) =
            SharedTabs.of(listOf(a, b), locked, asked, emptyList()) { "Clinic hours" }.tabs.map { it.title }
        assertEquals(listOf("Clinic hours", "Clinic hours"), titles(locked = false, asked = true))
        assertEquals(listOf(null, null), titles(locked = true, asked = true))
        assertEquals(listOf(null, null), titles(locked = false, asked = false))
        // A locked window does not even look a title up.
        SharedTabs.of(listOf(a), locked = true, asked = true, emptyList()) { throw AssertionError("read while locked") }
    }

    @Test fun `a tile without a title keeps its number and says whether it is locked`() {
        val tabs = SharedTabs.of(listOf(a, b), locked = false, asked = true, listOf("tab-12")) { "Clinic hours" }
        val bare = tabs.withoutTitles()
        assertFalse(bare.named)
        assertEquals(listOf(a, b), bare.tabs.map { it.key })
        assertEquals(listOf(1, 2), bare.tabs.map { it.number })
        assertEquals(listOf("tab-12"), bare.order)
        assertTrue(tabs.named)
    }

    @Test fun `no title can reach a log or a saved object through these types`() {
        val tabs = SharedTabs.of(listOf(a), locked = false, asked = true, emptyList()) { "Clinic hours" }
        for (value in listOf<Any>(tabs, tabs.tabs.single(), "${tabs.tabs}")) assertFalse("Clinic" in value.toString())
        for (type in listOf(SharedTabs::class.java, SharedTab::class.java)) {
            assertFalse(Serializable::class.java.isAssignableFrom(type))
            assertFalse(android.os.Parcelable::class.java.isAssignableFrom(type))
        }
        // The one type an intent or a request may carry has no room for words.
        assertEquals(setOf(String::class.java, Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, SharedTabKey::class.java),
            listOf(SharedTabKey::class.java, ShowRequest::class.java).flatMap { type -> type.declaredFields.map { it.type } }.toSet())
        assertEquals(listOf("ref"), SharedTabKey::class.java.declaredFields.filter { it.type == String::class.java }.map { it.name })
        assertTrue(ShowRequest::class.java.declaredFields.none { it.type == String::class.java })
    }

    @Test fun `an address that stands in for a title is not a title`() {
        val address = "https://www.clinic.example/visit/hours?name=1"
        assertEquals("Clinic hours", shownTitle(" Clinic\nhours ", address))
        for (title in listOf(null, "", "  ", "clinic.example", "www.clinic.example", "Clinic.Example/", address,
            "clinic.example/visit", "www.clinic.example/visit/hours?name=1", "https://other.example/a", "clinic.example/other")) {
            assertNull("$title", shownTitle(title, address))
        }
        assertEquals("An ordinary word that starts the address stays", "clinic", shownTitle("clinic", address))
        assertEquals(120, shownTitle("x".repeat(500), address)?.length)
        assertEquals("a letter is never cut in two", 119, shownTitle("x".repeat(119) + "\uD83D\uDCC4", address)?.length)
        assertEquals("ab", shownTitle("\u202eab\u2066", address))
        assertEquals("New private tab", shownTitle("New private tab", null))
    }

    @Test fun `a tab keeps its place when it changes profile`() {
        val order = listOf("tab-1", "tab-2", "tab-3")
        assertEquals(order, mergeTabOrder(order, listOf("tab-1", "tab-3"), listOf("tab-2")))
        assertEquals(order, mergeTabOrder(order, listOf("tab-1"), listOf("tab-2", "tab-3")))
    }

    @Test fun `both windows compute the same order`() {
        // Nothing arranged yet: Personal first, then Private. A child goes after the tab that opened it.
        assertEquals(listOf("tab-1", "tab-2", "tab-9"), mergeTabOrder(emptyList(), listOf("tab-1", "tab-2"), listOf("tab-9")))
        assertEquals(listOf("tab-1", "tab-9", "tab-2"),
            mergeTabOrder(emptyList(), listOf("tab-1", "tab-2"), listOf("tab-9")) { if (it == "tab-9") "tab-1" else null })
        // A new tab follows its neighbour in its own window, and a closed one leaves no gap.
        assertEquals(listOf("tab-1", "tab-9", "tab-10", "tab-2"),
            mergeTabOrder(listOf("tab-1", "tab-7", "tab-9", "tab-2"), listOf("tab-1", "tab-2"), listOf("tab-9", "tab-10")))
        assertEquals(listOf("tab-5", "tab-1"), mergeTabOrder(listOf("tab-1"), listOf("tab-5", "tab-1"), emptyList()))
    }

    @Test fun `each window's own order wins among its own tabs`() {
        assertEquals(listOf("tab-3", "tab-9", "tab-1"),
            mergeTabOrder(listOf("tab-1", "tab-9", "tab-3"), listOf("tab-3", "tab-1"), listOf("tab-9")))
    }

    @Test fun `tabs of the other window stand between groups and never inside one`() {
        val blocks = listOf(setOf("tab-1") to "one", setOf("tab-2", "tab-3") to "group", setOf("tab-4") to "four", emptySet<String>() to "empty")
        assertEquals(listOf("one", "P9", "group", "P8", "four", "empty"), placeBetween(
            listOf("tab-1", "tab-9", "tab-2", "tab-8", "tab-3", "tab-4"), blocks, mapOf("tab-9" to "P9", "tab-8" to "P8")))
        // A pinned or inactive tab has its own section; its neighbours still find a place.
        assertEquals(listOf("P9", "one", "group", "four", "empty"),
            placeBetween(listOf("tab-77", "tab-9", "tab-1", "tab-2", "tab-3", "tab-4"), blocks, mapOf("tab-9" to "P9")))
    }
}
