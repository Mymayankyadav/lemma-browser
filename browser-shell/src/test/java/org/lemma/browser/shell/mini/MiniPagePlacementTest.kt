// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.tabs.TabSessionKind

class MiniPagePlacementTest {
    @Test fun bothMenuChoicesNeedTheActualUnlockedPersonalSession() {
        val token = Any()
        for (kind in TabSessionKind.entries) for (line in listOf(false, true)) {
            for (locked in listOf(false, true)) for (covered in listOf(false, true)) {
                for (same in listOf(false, true)) {
                    val request = miniPlacementDocument(token, kind, line, locked, covered, same)
                    if (line && !locked && !covered && same && kind == TabSessionKind.PERSONAL) {
                        assertSame(token, request)
                    } else {
                        assertNull(request)
                        val placement = MiniPagePlacement()
                        placement.toggle(token, request)
                        placement.requestButton(token, request)
                        assertFalse(placement.enter(token, true, true))
                        assertFalse(placement.takeButton(token, true))
                    }
                }
            }
        }
    }

    @Test fun aNonVideoPageFloatsOnlyAfterAnExplicitChoiceOnThatDocument() {
        val page = Any()
        val next = Any()
        val placement = MiniPagePlacement()
        assertFalse(placement.enter(page, true, true))
        placement.toggle(page, page)
        assertTrue(placement.enabled(page))
        assertFalse(placement.enter(page, false, true))
        assertFalse(placement.enter(page, true, false))
        assertFalse(placement.enter(next, true, true))
        assertTrue(placement.enter(page, true, true))
        assertTrue(placement.showing(page))
        assertFalse(placement.showing(next))
        assertFalse(placement.enter(page, true, true))
        assertTrue(placement.returned(page))
        assertFalse(placement.showing(page))
        placement.toggle(page, page)
        assertFalse(placement.enter(page, true, true))
        placement.toggle(page, page)
        assertTrue(placement.enter(page, true, true))
        placement.retain(next)
        placement.retain(page)
        assertFalse(placement.showing(page))
        assertFalse(placement.enabled(page))
        assertFalse(placement.enabled(next))
        assertFalse(placement.returned(page))
    }

    @Test fun putAsideWaitsForFocusOnceAndDropsStaleMenuChoices() {
        val page = Any()
        val next = Any()
        val placement = MiniPagePlacement()
        placement.toggle(page, page)
        placement.requestButton(page, page)
        assertFalse(placement.enabled(page))
        assertFalse(placement.takeButton(page, false))
        assertTrue(placement.takeButton(page, true))
        assertFalse(placement.takeButton(page, true))
        placement.requestButton(page, page)
        assertFalse(placement.takeButton(next, true))
        assertFalse(placement.takeButton(page, true))
        placement.requestButton(page, next)
        assertFalse(placement.takeButton(next, true))
        placement.requestButton(page, page)
        placement.retain(null)
        assertFalse(placement.takeButton(page, true))
    }
}
