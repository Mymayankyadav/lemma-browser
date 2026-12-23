// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.lemma.browser.approvals.look.Assistant
import java.time.Instant
import java.util.UUID

class LinePresenceTest {
    private val now = Instant.ofEpochSecond(1_000)
    private val attachment = CompanionAttachment(UUID.randomUUID(), 1, now.plusSeconds(30))

    @Test fun unidentifiedAttachmentNeverClaimsAProvider() {
        assertEquals(Assistant.OTHER, attachment.assistant)
        for (identity in Assistant.entries) {
            val live = CompanionPresence.Listening(attachment.copy(assistant = identity))
            assertEquals(identity, lineRecipient(live, now, true, true, true))
            assertNull(lineRecipient(live, now, false, true, true))
            assertNull(lineRecipient(live, now, true, false, true))
            assertNull(lineRecipient(live, now, true, true, false))
            assertNull(lineRecipient(live, attachment.expiresAt, true, true, true))
        }
    }

    @Test fun handOffLapsedAndMissingGroupsNeverAdvertiseAListener() {
        for (state in listOf(null, CompanionPresence.HandOff, CompanionPresence.Lapsed(now))) {
            assertNull(lineRecipient(state, now, true, true, true))
        }
    }
}
