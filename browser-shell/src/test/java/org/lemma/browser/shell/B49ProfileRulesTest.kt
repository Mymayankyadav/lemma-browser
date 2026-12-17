// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.profiles.OpenSource
import org.lemma.browser.shell.profiles.PrivateProfileRefs
import org.lemma.browser.shell.profiles.ProfileOpenRequest
import org.lemma.browser.shell.profiles.ProfileResolution
import org.lemma.browser.shell.profiles.ProfileRules
import org.lemma.browser.shell.profiles.TabProfile
import org.lemma.browser.shell.profiles.TabProfileKind
import org.lemma.browser.shell.profiles.decodePersonalProfile
import org.lemma.browser.shell.profiles.encodePersonalProfile

class B49ProfileRulesTest {
    private val personal = TabProfile("tab-1", TabProfileKind.PERSONAL, 7, null, null, "personal")
    private val privateTab = TabProfile("tab-2", TabProfileKind.PRIVATE, 1, null, null, "private-root")

    // The shared fixture has one JSON case per line. Decode its restricted scalar/object
    // schema without Android's stubbed org.json implementation in local JVM tests.
    private fun field(json: String, key: String): String? {
        val match = Regex(""""$key"\s*:\s*(?:"([^"]*)"|(null|-?\d+))""").find(json)
            ?: error("Missing $key in $json")
        return match.groups[1]?.value ?: match.groups[2]?.value?.takeUnless { it == "null" }
    }

    private fun kind(wire: String) = TabProfileKind.entries.single { it.wire == wire }

    @Test fun everySharedFixtureCase() {
        val fixture = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .map { File(it, "tests/profiles/tab_open_examples.json") }.firstOrNull { it.isFile }
        assertNotNull("Shared profile fixture is missing", fixture)
        val lines = checkNotNull(fixture).readLines()
        assertEquals("profiles-v1", field(lines.single { it.contains("\"revision\"") }, "revision"))
        val cases = lines.filter { it.trimStart().startsWith("{\"name\"") }
        assertTrue(cases.size >= 14)
        assertEquals(cases.size, cases.map { field(it, "name") }.distinct().size)
        for (case in cases) {
            val name = checkNotNull(field(case, "name"))
            assertEquals(name, "tab_open", field(case, "operation"))
            val source = field(case, "source_kind").let { wire -> OpenSource.entries.single { it.wire == wire } }
            val tabsJson = Regex(""""tabs":\[(.*?)]""").find(case)?.groupValues?.get(1)
                ?: error("Missing tabs: $name")
            val live = Regex("""\{[^{}]*}""").findAll(tabsJson).map { match ->
                val tab = match.value
                val ref = checkNotNull(field(tab, "ref"))
                val tabKind = kind(checkNotNull(field(tab, "kind")))
                TabProfile(ref, tabKind, checkNotNull(field(tab, "version")).toInt(), null, null,
                    if (tabKind == TabProfileKind.PERSONAL) "personal" else "private-$ref")
            }.toList()
            val selected = field(case, "selected_tab")
            assertTrue(name, live.any { it.ref == selected })
            val override = if (source == OpenSource.OWNER_OVERRIDE) kind(checkNotNull(field(case, "override_kind"))) else null
            val result = ProfileRules.resolve(ProfileOpenRequest(source, field(case, "opener_ref"),
                field(case, "opener_version")?.toInt(), override, "private-new"), live)
            val expected = Regex(""""expect":(\{[^{}]*})""").find(case)?.groupValues?.get(1)
                ?: error("Missing expect: $name")
            if (expected.contains("\"reject\"")) {
                assertEquals(name, ProfileResolution.Reject(checkNotNull(field(expected, "reject"))), result)
            } else {
                val expectedKind = kind(checkNotNull(field(expected, "kind")))
                val opener = live.singleOrNull { it.ref == field(case, "opener_ref") }
                val context = when {
                    expectedKind == TabProfileKind.PERSONAL -> "personal"
                    opener?.kind == TabProfileKind.PRIVATE -> opener.context
                    else -> "private-new"
                }
                assertEquals(name, ProfileResolution.Open(expectedKind, opener?.ref, context), result)
            }
        }
    }

    @Test fun popupUsesOpenerAfterFocusChange() {
        assertEquals(ProfileResolution.Open(TabProfileKind.PERSONAL, personal.ref, personal.context),
            ProfileRules.resolve(ProfileOpenRequest(OpenSource.POPUP, personal.ref, personal.version),
                listOf(privateTab, personal)))
    }

    @Test fun childrenKeepTheirProfileWhenParentSwitches() {
        val childOpen = ProfileRules.resolve(ProfileOpenRequest(OpenSource.LINK, privateTab.ref, privateTab.version),
            listOf(privateTab)) as ProfileResolution.Open
        val child = TabProfile("tab-3", childOpen.kind, 1, childOpen.openerRef, privateTab.version, childOpen.context)
        val switched = privateTab.copy(kind = TabProfileKind.PERSONAL, version = 2, context = "personal")
        assertEquals(ProfileResolution.Reject("stale_opener"),
            ProfileRules.resolve(ProfileOpenRequest(OpenSource.POPUP, privateTab.ref, privateTab.version), listOf(switched, child)))
        assertEquals(ProfileResolution.Open(TabProfileKind.PRIVATE, child.ref, privateTab.context),
            ProfileRules.resolve(ProfileOpenRequest(OpenSource.LINK, child.ref, child.version), listOf(switched, child)))
    }

    @Test fun switchedTabsAndTheirChildrenReserveEvenRefsAcrossTrayAndProcessRecreation() {
        val firstProcess = PrivateProfileRefs()
        val first = privateTab.copy(ref = firstProcess.allocateRef())
        val switched = first.copy(kind = TabProfileKind.PERSONAL, version = 2, context = "personal")
        val retained = checkNotNull(decodePersonalProfile(encodePersonalProfile(switched)))
        val child = personal.copy(ref = "tab-99", openerRef = firstProcess.allocateRef(), openerVersion = 1)
        firstProcess.advanceTo(2L) // An earlier launch cannot rewind a live process.
        assertEquals("tab-6", firstProcess.allocateRef())
        assertEquals(4L, PrivateProfileRefs.floorAbove(sequenceOf(retained)))
        assertEquals(6L, PrivateProfileRefs.floorAbove(sequenceOf(child)))

        val recreated = PrivateProfileRefs()
        recreated.advanceTo(PrivateProfileRefs.floorAbove(sequenceOf(retained, child)))
        val second = switched.copy(ref = recreated.allocateRef())
        assertEquals("tab-6", second.ref)
        val live = listOf(retained, child, second)
        assertEquals(live.size, live.map { it.ref }.distinct().size)
        for (opener in listOf(retained, second)) {
            assertEquals(ProfileResolution.Open(TabProfileKind.PERSONAL, opener.ref, "personal"),
                ProfileRules.resolve(ProfileOpenRequest(OpenSource.POPUP, opener.ref, opener.version), live))
        }
    }

    @Test fun nonNativeOverrideIsRefused() {
        for (source in listOf(OpenSource.STANDALONE, OpenSource.LINK, OpenSource.POPUP)) {
            assertEquals(ProfileResolution.Reject("invalid_override"),
                ProfileRules.resolve(ProfileOpenRequest(source, privateTab.ref, privateTab.version, TabProfileKind.PERSONAL),
                    listOf(privateTab)))
        }
    }
    @Test fun restoredPersonalMetadataKeepsRefVersionAndOpener() {
        val child = personal.copy(ref = "tab-3", version = 2, openerRef = personal.ref, openerVersion = personal.version)
        val restored = decodePersonalProfile(encodePersonalProfile(child))
        assertEquals(child, restored)
        assertEquals(personal, decodePersonalProfile(encodePersonalProfile(personal)))
        assertNull(decodePersonalProfile("tab-3|2|tab-1|"))
        assertNull(decodePersonalProfile("tab-3|0||"))
    }
}
