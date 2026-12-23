// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.approvals.look.Assistant
import java.time.Instant
import java.util.UUID

class LineDestinationTest {
    private val now = Instant.ofEpochSecond(100)
    private val page = CompanionTab("one", "group", "https://test.example/")
    private val listener = CompanionAttachment(UUID.randomUUID(), 2, now.plusSeconds(5))
    private val opened = LineDestination(page, listener)

    @Test fun aDifferentTabGroupOrDocumentNeedsItsOwnTap() {
        assertTrue(opened.accepts(page, listener, now))
        for (other in listOf(null, page.copy(id = "two"), page.copy(group = "new"),
            page.copy(address = "https://test.example/other"))) {
            assertFalse(opened.accepts(other, listener, now))
        }
    }

    @Test fun aChangedOrExpiredListenerCannotReceiveTheOldTap() {
        for (other in listOf(null, listener.copy(sessionId = UUID.randomUUID()), listener.copy(version = 3),
            listener.copy(assistant = Assistant.CLAUDE), listener.copy(expiresAt = now.plusSeconds(10)))) {
            assertFalse(opened.accepts(page, other, now))
        }
        assertFalse(opened.accepts(page, listener, listener.expiresAt))
    }
}
