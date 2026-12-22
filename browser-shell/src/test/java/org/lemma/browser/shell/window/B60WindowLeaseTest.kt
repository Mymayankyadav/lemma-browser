// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.window

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.window.WindowLease.Place

/** Private stays unlocked only across a switch that Lemma started. Every other path must lock it. */
class B60WindowLeaseTest {
    private val lease = WindowLease(limitMillis = 100)

    private fun behindPersonal() {
        lease.privateInFront(0)
        assertTrue(lease.startPersonal(0))
        assertTrue(lease.privateLeft(1))
        assertTrue(lease.personalInFront(50))
    }

    @Test fun aSwitchToPersonalAndBackKeepsPrivateOpen() {
        behindPersonal()
        assertTrue("The Personal window may stay in front for any time", lease.held(1_000_000))

        assertTrue(lease.startPrivate(1_000_000))
        assertTrue(lease.privateInFront(1_000_099))
        assertEquals(Place.PRIVATE, lease.place)
    }

    @Test fun leavingWithoutASwitchEndsTheLease() {
        lease.privateInFront(0)
        assertFalse(lease.privateLeft(1))
        assertEquals(Place.AWAY, lease.place)
        assertFalse("A late report cannot reopen it", lease.personalInFront(2))
        assertFalse(lease.held(2))
    }

    @Test fun aWindowThatNeverReportsEndsTheLeaseAtTheDeadline() {
        lease.privateInFront(0)
        lease.startPersonal(0)
        assertTrue(lease.privateLeft(99))
        assertFalse("Not before the deadline", lease.expire(99))
        assertTrue(lease.expire(100))
        assertFalse(lease.personalInFront(101))
        assertFalse(lease.expire(200))
    }

    @Test fun aReportAfterTheDeadlineDoesNotRescueASwitch() {
        lease.privateInFront(0)
        lease.startPersonal(0)
        assertFalse(lease.held(100))
        assertFalse(lease.personalInFront(100))
        assertEquals(Place.AWAY, lease.place)
    }

    @Test fun theSwitchBackHasItsOwnDeadline() {
        behindPersonal()
        lease.startPrivate(500)
        assertFalse("Private came forward too late", lease.privateInFront(600))
        assertEquals(Place.PRIVATE, lease.place)
    }

    @Test fun leavingThePersonalWindowIsLeavingLemma() {
        behindPersonal()
        assertTrue(lease.personalLeft())
        assertFalse(lease.held(60))
        assertFalse(lease.privateInFront(61))
        assertFalse("It locks once", lease.personalLeft())
    }

    @Test fun aPersonalProcessThatEndsHalfWayToPrivateLocks() {
        behindPersonal()
        lease.startPrivate(60)
        assertTrue(lease.personalLeft())
        assertFalse(lease.privateInFront(61))
    }

    @Test fun privateShownWithoutASwitchLocks() {
        behindPersonal()
        assertFalse("Android uncovered the window; nobody asked for it", lease.privateInFront(70))
    }

    @Test fun thePersonalWindowClosingLaterDoesNotLockPrivateInFront() {
        behindPersonal()
        lease.startPrivate(60)
        lease.privateInFront(70)
        assertFalse(lease.personalLeft())
        assertEquals(Place.PRIVATE, lease.place)
    }

    @Test fun aRefusedSwitchReturnsToTheWindowThatAsked() {
        lease.privateInFront(0)
        lease.startPersonal(0)
        lease.switchFailed()
        assertEquals(Place.PRIVATE, lease.place)
        assertFalse("Leaving afterwards locks as before", lease.privateLeft(1))

        behindPersonal()
        lease.startPrivate(60)
        lease.switchFailed()
        assertEquals(Place.PERSONAL, lease.place)
        assertTrue(lease.personalLeft())
    }

    @Test fun onlyTheWindowInFrontCanStartASwitch() {
        assertFalse(lease.startPersonal(0))
        assertFalse(lease.startPrivate(0))
        lease.privateInFront(0)
        assertFalse("Personal is not in front", lease.startPrivate(0))
        behindPersonal()
        assertFalse(lease.startPersonal(60))
    }

    @Test fun homeScreenOffAndStopEndEveryState() {
        val states = listOf<() -> Unit>(
            { lease.privateInFront(0) },
            { lease.privateInFront(0); lease.startPersonal(0) },
            { behindPersonal() },
            { behindPersonal(); lease.startPrivate(60) },
        )
        for (enter in states) {
            enter()
            assertTrue(lease.end())
            assertFalse(lease.held(61))
            assertFalse(lease.privateInFront(61))
        }
        lease.end()
        assertFalse("Nothing was open", lease.end())
    }

    @Test fun theLimitIsThreeSeconds() = assertEquals(3_000L, WindowLease.LIMIT_MILLIS)
}
