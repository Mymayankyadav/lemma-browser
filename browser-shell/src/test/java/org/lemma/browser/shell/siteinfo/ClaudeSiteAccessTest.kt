// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.siteinfo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaudeSiteAccessTest {
    private val now = 10_000L
    private val readOnly = ClaudeSiteAccess.Granted(
        ClaudeSiteLevel.READ_ONLY, "fixture-session", ClaudeGrantDuration.Session(now + 60),
    )
    private val everyday = ClaudeSiteAccess.Granted(
        ClaudeSiteLevel.EVERYDAY, "fixture-everyday", ClaudeGrantDuration.UntilRevoked,
    )

    @Test fun privateTabsNeverExposeAnyAccessStateOrAction() {
        listOf(null, ClaudeSiteAccess.NotOnList, ClaudeSiteAccess.NeverAsk, readOnly, everyday).forEach { state ->
            assertNull(claudeSiteRow(privateMode = true, state, now))
        }
    }

    @Test fun neverAskAndUnavailableSitesOfferNoAction() {
        val neverAsk = row(ClaudeSiteAccess.NeverAsk)
        assertEquals(ClaudeSiteAccess.NeverAsk, neverAsk.access)
        assertNull(neverAsk.revokeGrantId)
        assertFalse(neverAsk.canOpenPhoneApproval)
        assertNull(row(null).revokeGrantId)
        assertFalse(row(null).canOpenPhoneApproval)
    }

    @Test fun notifiedGrantsExposeTheirDurationAndOnlyTheirExistingRevokeId() {
        val read = row(readOnly)
        assertEquals(readOnly, read.access)
        assertEquals(ClaudeGrantDuration.Session(now + 60), (read.access as ClaudeSiteAccess.Granted).duration)
        assertEquals("fixture-session", read.revokeGrantId)
        assertTrue(read.canOpenPhoneApproval)

        val persistent = row(everyday)
        assertEquals(ClaudeGrantDuration.UntilRevoked, (persistent.access as ClaudeSiteAccess.Granted).duration)
        assertEquals("fixture-everyday", persistent.revokeGrantId)
        assertFalse(persistent.canOpenPhoneApproval)
    }

    @Test fun expiredAndRevokedGrantsCannotBeActedOnEvenIfTheHostStillDisclosesThem() {
        val expired = requireNotNull(claudeSiteRow(privateMode = false, readOnly, now + 60))
        assertEquals(ClaudeSiteAccess.NotOnList, expired.access)
        assertNull(expired.revokeGrantId)
        val revoked = requireNotNull(claudeSiteRow(privateMode = false, everyday, now, setOf(everyday.grantId)))
        assertEquals(ClaudeSiteAccess.NotOnList, revoked.access)
        assertNull(revoked.revokeGrantId)
        assertTrue(revoked.canOpenPhoneApproval)
    }

    @Test fun onlyPersonalActionsReachTheHostAndLooseningOnlyOpensPhoneApproval() {
        val events = mutableListOf<String>()
        val host = object : ClaudeSiteAccessHost {
            override fun readSiteAccess(origin: String, onResult: (ClaudeSiteAccess?) -> Unit) {
                events += "read $origin"
                onResult(readOnly)
            }
            override fun revokeGrant(grantId: String, onResult: (Boolean) -> Unit) {
                events += "revoke $grantId"
                onResult(true)
            }
            override fun openPhoneApproval(origin: String) {
                events += "phone $origin"
            }
        }
        val origin = "https://fixture.example.invalid"
        val privateActions = ClaudeSiteAccessActions(true, origin, host)
        privateActions.read { events += "private callback" }
        privateActions.revoke(row(readOnly)) { events += "private callback" }
        privateActions.openPhoneApproval(row(ClaudeSiteAccess.NotOnList))
        assertTrue(events.isEmpty())

        val personal = ClaudeSiteAccessActions(false, origin, host)
        personal.read { assertEquals(readOnly, it) }
        personal.revoke(row(ClaudeSiteAccess.NeverAsk)) { events += "incorrect callback" }
        personal.openPhoneApproval(row(ClaudeSiteAccess.NeverAsk))
        personal.revoke(row(readOnly)) { assertTrue(it) }
        personal.openPhoneApproval(row(readOnly))
        assertEquals(listOf("read $origin", "revoke fixture-session", "phone $origin"), events)
    }

    private fun row(access: ClaudeSiteAccess?): ClaudeSiteRow = requireNotNull(claudeSiteRow(false, access, now))
}
