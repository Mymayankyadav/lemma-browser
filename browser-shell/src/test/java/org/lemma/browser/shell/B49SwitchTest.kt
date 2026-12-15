// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.lemma.browser.shell.chrome.profileSwitchLabel
import org.lemma.browser.shell.chrome.requestProfileSwitch
import org.lemma.browser.shell.profiles.ProfileSwitchHost
import org.lemma.browser.shell.profiles.TabProfileKind
import org.lemma.browser.shell.profiles.TabProfile
import org.lemma.browser.shell.profiles.TabTransferOrigin

class B49SwitchTest {
    private class Host(var kind: TabProfileKind, val pending: Boolean) : ProfileSwitchHost {
        var switches = 0
        override fun currentProfile() = kind
        override fun hasPendingWork() = pending
        override fun switchProfile() {
            switches++
            kind = if (kind == TabProfileKind.PRIVATE) TabProfileKind.PERSONAL else TabProfileKind.PRIVATE
        }
    }

    @Test fun nativeSwitchCarriesIncrementedVersionAndStableIdentity() {
        val prior = TabProfile("tab-17", TabProfileKind.PERSONAL, 7, "tab-3", 2, "personal")
        val destination = TabTransferOrigin.switch(prior)
        assertEquals("tab-17", destination.ref)
        assertEquals(8, destination.version)
        assertEquals("tab-3", destination.openerRef)
        assertEquals(2, destination.openerVersion)
        assertEquals(true, destination.switching)
        val child = TabTransferOrigin.child(prior)
        assertEquals(prior.ref, child.ref)
        assertEquals(prior.version, child.version)
        assertEquals(false, child.switching)
    }

    @Test fun labelsDescribeTheOppositeProfile() {
        assertEquals(R.string.b49_switch_from_private, profileSwitchLabel(TabProfileKind.PRIVATE))
        assertEquals(R.string.b49_switch_from_personal, profileSwitchLabel(TabProfileKind.PERSONAL))
    }

    @Test fun noPendingWorkSwitchesAtOnce() {
        val host = Host(TabProfileKind.PRIVATE, false)
        var confirmation: (() -> Unit)? = null
        requestProfileSwitch(host) { confirmation = it }
        assertNull(confirmation)
        assertEquals(1, host.switches)
        assertEquals(TabProfileKind.PERSONAL, host.kind)
    }

    @Test fun stayLeavesProfileAndWorkAlone() {
        val host = Host(TabProfileKind.PERSONAL, true)
        var confirmation: (() -> Unit)? = null
        requestProfileSwitch(host) { confirmation = it }
        assertNotNull(confirmation)
        assertEquals(0, host.switches)
        assertEquals(TabProfileKind.PERSONAL, host.kind)
        // Stay dismisses the sheet without calling the confirmation.
        checkNotNull(confirmation).invoke()
        assertEquals(1, host.switches)
        assertEquals(TabProfileKind.PRIVATE, host.kind)
    }
    @Test fun stayingNeverInvokesSwitchInEitherDirection() {
        for (kind in TabProfileKind.values()) {
            val host = Host(kind, true)
            var asked = false
            requestProfileSwitch(host) { asked = true }
            assertEquals(true, asked)
            assertEquals(0, host.switches)
            assertEquals(kind, host.kind)
        }
    }
}
