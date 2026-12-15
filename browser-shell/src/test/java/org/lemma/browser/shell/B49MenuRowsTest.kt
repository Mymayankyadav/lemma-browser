// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.profiles.OneUsePersonalUrl
import org.lemma.browser.shell.profiles.OpenSource
import org.lemma.browser.shell.profiles.ProfileLinkActions
import org.lemma.browser.shell.profiles.ProfileLinkTarget
import org.lemma.browser.shell.profiles.TabProfileKind

class B49MenuRowsTest {
    @Test fun destinationsAndDispatchFollowTheOpener() {
        val calls = mutableListOf<Pair<TabProfileKind, OpenSource>>()
        val registry = MenuRegistry()
        ProfileLinkActions.register(registry, object : ProfileLinkTarget {
            override fun openLink(url: String, inGroup: Boolean, kind: TabProfileKind, source: OpenSource) {
                assertEquals("https://example.invalid/", url)
                calls += kind to source
            }
        }) { _, _ -> true }
        registry.register(MenuIds.NewTab) {}
        registry.register(MenuIds.NewPrivateTab) {}
        for (privateMode in listOf(false, true)) {
            val own = if (privateMode) TabProfileKind.PRIVATE else TabProfileKind.PERSONAL
            val other = if (privateMode) TabProfileKind.PERSONAL else TabProfileKind.PRIVATE
            val overrideId = if (privateMode) MenuIds.OpenLinkPersonalTab else MenuIds.OpenLinkPrivateTab
            val link = MenuContext(MenuTarget.LINK, isPrivate = privateMode, linkUrl = "https://example.invalid/")
            val rows = registry.actions(link)
            assertEquals(listOf(MenuIds.OpenLinkNewTab, MenuIds.OpenLinkInGroup, overrideId), rows.map { it.id })
            assertEquals(listOf(own, own, other), rows.map { it.destination })
            assertTrue(registry.perform(MenuIds.OpenLinkNewTab, link))
            assertTrue(registry.perform(overrideId, link))
            assertFalse(registry.perform(if (privateMode) MenuIds.OpenLinkPrivateTab else MenuIds.OpenLinkPersonalTab, link))
            val image = MenuContext(MenuTarget.IMAGE, isPrivate = privateMode, imageUrl = "https://example.invalid/")
            assertEquals(own, registry.actions(image).single().destination)
            val page = MenuContext(MenuTarget.PAGE, isPrivate = privateMode)
            assertEquals(listOf(TabProfileKind.PRIVATE, TabProfileKind.PERSONAL), registry.actions(page).map { it.destination })
            assertEquals("New Personal tab", registry.actions(page).last().label)
        }
        assertEquals(listOf(TabProfileKind.PERSONAL to OpenSource.LINK, TabProfileKind.PRIVATE to OpenSource.OWNER_OVERRIDE,
            TabProfileKind.PRIVATE to OpenSource.LINK, TabProfileKind.PERSONAL to OpenSource.OWNER_OVERRIDE), calls)
    }

    @Test fun capabilityRejectsReplayAndExpiredRead() {
        val url = "https://example.invalid/"
        val live = OneUsePersonalUrl(url, 10_000)
        assertEquals(url, live.take(9_999))
        assertNull(live.take(9_999))
        val expired = OneUsePersonalUrl(url, 10_000)
        assertNull(expired.take(10_000))
    }
}
