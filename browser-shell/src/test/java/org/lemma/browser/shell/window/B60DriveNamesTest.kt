// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.window

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.agent.DriveTab
import org.lemma.browser.agent.tabs.DriveTabBinding
import org.lemma.browser.agent.tabs.DriveTabIdentity
import org.lemma.browser.agent.tabs.DriveTabProfile
import org.lemma.browser.approvals.DriveGroupNames
import org.lemma.browser.approvals.DriveGroupPresentation
import org.lemma.browser.core.NameShield
import org.lemma.browser.core.PrivateNames
import org.lemma.browser.core.ShieldedWindow

class B60DriveNamesTest {
    private class Window : ShieldedWindow {
        val frames = ArrayDeque<() -> Unit>()
        var protected = false
        override fun protect(on: Boolean) { protected = on }
        override fun afterNextFrame(task: () -> Unit) { frames += task }
        fun draw() = repeat(frames.size) { frames.removeFirst()() }
    }

    private class Group(shielded: Boolean = true) {
        val window = Window()
        var titles = mapOf(DriveTabBinding("t1", 1, DriveTabProfile.PERSONAL) to "Application form",
            DriveTabBinding("t2", 4, DriveTabProfile.PRIVATE) to "Program guide")
        var shown: Map<String, String?>? = null
        val names = DriveGroupNames(if (shielded) NameShield(window) else null) { titles }

        fun open() = apply {
            shown = null
            names.opened(mapOf("t1" to DriveTabProfile.PERSONAL, "t2" to DriveTabProfile.PRIVATE)) { shown = it }
        }

        fun named() = open().apply {
            names.front(true)
            window.draw()
            assertEquals(BOTH, shown)
        }
    }

    @Test fun `a Private name waits for a protected frame, a Personal one does not`() {
        val group = Group().open()
        assertEquals(PERSONAL, group.shown)
        assertFalse("a group behind another window needs no protection", group.window.protected)
        group.names.front(true)
        assertTrue(group.window.protected)
        assertEquals(PERSONAL, group.shown)
        group.window.draw()
        assertEquals(BOTH, group.shown)
    }

    @Test fun `a lock, another window in front and a closed group take the Private name at once`() {
        for (end in listOf<Pair<String, (DriveGroupNames) -> Unit>>(
            "lock" to { it.locked(true) }, "behind" to { it.front(false) }, "closed" to { it.closed() })) {
            val group = Group().named()
            end.second(group.names)
            assertEquals(end.first, if (end.first == "closed") emptyMap() else PERSONAL, group.shown)
            assertTrue("${end.first}: the last frame may still be on the screen", group.window.protected)
            group.window.draw()
            assertFalse(end.first, group.window.protected)
            group.titles += DriveTabBinding("t2", 5, DriveTabProfile.PRIVATE) to "Fees"
            group.names.changed()
            assertFalse("${end.first}: a later title stays out", group.shown!!.containsKey("t2"))
        }
    }

    @Test fun `a locked Private side gives no name to a group that opens later`() {
        val group = Group()
        group.names.locked(true)
        group.names.front(true)
        group.open()
        group.window.draw()
        assertEquals(PERSONAL, group.shown)
        group.names.locked(false)
        group.window.draw()
        assertEquals(BOTH, group.shown)
    }

    @Test fun `a tab that changed its profile or closed has no old name`() {
        val group = Group().named()
        group.titles = mapOf(DriveTabBinding("t2", 5, DriveTabProfile.PERSONAL) to "Program guide")
        group.names.changed()
        assertEquals(emptyMap<String, String?>(), group.shown)
        group.titles = emptyMap()
        group.names.changed()
        assertEquals(emptyMap<String, String?>(), group.shown)
    }

    @Test fun `a group drawn again keeps the protection and its names`() {
        val group = Group().named()
        group.names.closed()
        group.open()
        assertEquals("no frame between the two views", BOTH, group.shown)
        group.window.draw()
        assertTrue(group.window.protected)
    }

    @Test fun `a window that cannot be protected keeps the numbers`() {
        val group = Group(shielded = false).open()
        group.names.front(true)
        assertEquals(PERSONAL, group.shown)
    }

    @Test fun `the group's own model and Drive's tab list have no place for a page title`() {
        val tab = DriveTab("t2", "Program guide", true, true,
            DriveTabIdentity(DriveTabBinding("t2", 1, DriveTabProfile.PRIVATE), "root", null), false)
        assertFalse("Program" in DriveGroupPresentation.from("Task", listOf(tab)).toString())
        for (type in listOf(DriveTabIdentity::class.java, DriveTabBinding::class.java)) {
            assertTrue(type.declaredFields.none { "title" in it.name.lowercase() || "name" == it.name })
        }
    }

    /** Reports, the task thread, participants, the audit and the Companion cannot read what they do not know of. */
    @Test fun `only Drive's own screen reads its page titles`() {
        val root = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .first { File(it, "agent/GeckoDriveBrowser.kt").isFile }
        val sources = root.walkTopDown()
            .onEnter { it.name != "build" && it.name != "test" && it.name != "androidTest" && !it.name.startsWith(".") }
            .filter { it.extension == "kt" || it.extension == "java" }.toList()
        fun users(name: String) = sources.filter { Regex("\\b$name\\b") in it.readText() }.map { it.name }.toSet()
        assertEquals(setOf("GeckoDriveBrowser.kt", "GeckoDriveSeat.kt", "ClassifiedGeckoDriveSeat.kt"), users("ownerTitles"))
        assertEquals(setOf("DriveTabTitles.kt", "GeckoDriveBrowser.kt", "DriveChrome.kt"), users("DriveTabTitles"))
        assertEquals(setOf("DriveGroupNames.kt", "DriveChrome.kt"), users("DriveGroupNames"))
        assertEquals("the window link and Drive share the rule for a title, not the titles",
            setOf("GeckoDriveBrowser.kt", "B29TabView.kt"), users("org.lemma.browser.core.shownTitle"))
        val tabs = File(root, "agent/GeckoDriveBrowser.kt").readText()
        assertTrue("Drive's own tab list leaves the title out", "DriveTab(it.id, \"\", it.chat" in tabs)
    }

    @Test fun `every screen hears the Private lock once`() {
        var heard = 0
        val watch = PrivateNames.watch { heard++ }
        try {
            PrivateNames.report(true)
            PrivateNames.report(true)
            assertTrue(PrivateNames.locked)
            PrivateNames.report(false)
            assertEquals(2, heard)
        } finally {
            watch.close()
            PrivateNames.report(false)
        }
        PrivateNames.report(true)
        assertEquals(2, heard)
        PrivateNames.report(false)
    }

    private companion object {
        val PERSONAL = mapOf<String, String?>("t1" to "Application form")
        val BOTH = PERSONAL + ("t2" to "Program guide")
    }
}
