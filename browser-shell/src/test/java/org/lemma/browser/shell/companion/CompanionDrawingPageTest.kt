// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.lemma.browser.agent.watch.PageBox
import org.lemma.browser.agent.watch.ViewPageGeometry
import java.util.concurrent.CompletableFuture

class CompanionDrawingPageTest {
    private val tab = CompanionTab("one", "group", "https://fixture.invalid/")
    private val geometry = ViewPageGeometry("document", PageBox(0.0, 0.0, 100.0, 100.0), emptyMap())
    private val requests = mutableListOf<CompletableFuture<ViewPageGeometry>>()
    private var permitted = true
    private val page = CompanionDrawingPage({ permitted }) {
        CompletableFuture<ViewPageGeometry>().also(requests::add)
    }

    @Test fun invalidatedLayoutAndRetiredPortCannotPublishLateReplies() {
        val pending = page.read(tab)
        assertSame(pending, page.read(tab))
        page.invalidate()
        assertNull(pending.join())
        val afterLayout = page.read(tab)
        requests[0].complete(geometry.copy(documentId = "stale layout"))
        assertNull(page.current(tab))
        requests[1].complete(geometry)
        assertEquals(geometry, afterLayout.join())
        val beforeReload = page.documentVersion
        val atReload = page.read(tab)
        page.retireDocument()
        assertNotEquals(beforeReload, page.documentVersion)
        requests[2].complete(geometry)
        assertNull(atReload.join())
        assertNull(page.current(tab))
    }

    @Test fun tabSwitchRuleRevocationAndReleaseDropOldGeometry() {
        var publications = 0
        page.refresh(tab) { publications++ }
        requests.single().complete(geometry)
        assertEquals(1, publications)
        val old = page.read(tab)
        val other = tab.copy(id = "two")
        val current = page.read(other)
        requests[1].complete(geometry)
        assertNull(old.join())
        permitted = false
        requests[2].complete(geometry)
        assertNull(current.join())
        assertNull(page.current(other))
        permitted = true
        val afterRuleChange = page.read(other)
        page.release()
        val afterClosing = publications
        requests[3].complete(geometry)
        page.retireDocument()
        assertNull(afterRuleChange.join())
        assertNull(page.current(other))
        assertEquals(afterClosing, publications)
    }
}
