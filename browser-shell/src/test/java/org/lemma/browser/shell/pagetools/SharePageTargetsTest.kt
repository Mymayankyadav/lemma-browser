// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.approvals.look.LineServices
import org.lemma.browser.approvals.look.OtherDevice
import org.lemma.browser.approvals.look.TutorNote
import org.lemma.browser.approvals.look.Undo

class SharePageTargetsTest {
    private val link = "https://pages.example/one?keep=9&utm_source=a"
    private val clean = "https://pages.example/one?keep=9"
    private val tablet = OtherDevice("tablet", "Tablet")

    @Test fun noAccountNoDevicesOrNoSendDoesNotOfferARow() {
        val none = LineServices(devices = { it(emptyList()) }, sendPage = { _, _, _, _ -> error("Unexpected") })
        val listOnly = LineServices(devices = { error("Do not even request unavailable actions") })
        for (services in listOf(LineServices(), none, listOnly)) {
            val targets = SharePageTargets(services, { true }, { it() })
            targets.devices { fail() }
            assertFalse(targets.tutorAvailable)
            targets.send(tablet, link, "One") { fail() }
        }
    }

    @Test fun firstThreeDistinctRowsInOrderAndOnlyOneChosenAddress() {
        val fourth = OtherDevice("four", "Other")
        val devices = listOf(OtherDevice("", "Unknown"), tablet, OtherDevice("tablet", "Duplicate"),
            OtherDevice("two", "Laptop"), OtherDevice("three", "Phone"), fourth)
        var offered = listOf<OtherDevice>()
        var calls = 0
        val targets = SharePageTargets(LineServices(
            devices = { it(devices); it(listOf(fourth)) },
            sendPage = { device, address, title, done ->
                calls++
                assertSame(tablet, device)
                assertEquals(clean, address)
                assertEquals("One", title)
                done(true)
                done(false)
            },
        ), { true }, { it() })
        targets.devices { offered = it }
        targets.devices { fail() }
        assertEquals(listOf("Tablet", "Laptop", "Phone"), offered.map { it.name })
        assertEquals(0, calls)
        targets.send(OtherDevice(tablet.id, tablet.name), link, "One") { fail() }
        targets.send(fourth, link, "One") { fail() }
        var notes = 0
        targets.send(offered.first(), CleanLink.withoutTracking(link), "One") { assertTrue(it); notes++ }
        targets.send(offered.last(), link, "One") { fail() }
        assertEquals(1, calls)
        assertEquals(1, notes)
    }

    @Test fun cancelledAndStaleCallbacksDoNotAppearOrSend() {
        val posted = mutableListOf<() -> Unit>()
        var current = false
        var requests = 0
        val services = LineServices(
            devices = { requests++; it(listOf(tablet)) },
            sendPage = { _, _, _, _ -> error("Must stay on the same page") },
            giveToTutor = { _, _ -> error("Must stay on the same page") },
        )
        val targets = SharePageTargets(services, { current }, { posted.add(it) })
        targets.devices { fail() }
        assertFalse(targets.tutorAvailable)
        assertEquals(0, requests)
        current = true
        targets.devices { fail() }
        current = false
        posted.single().invoke()
        targets.send(tablet, link, "One") { fail() }
        targets.give(link, "One") { fail() }
    }

    @Test fun originalLinkWhenRequestedAndNoOptimisticSuccessOrLateReceipt() {
        for (leave in listOf(false, true)) {
            var valid = true
            var answer: ((Boolean) -> Unit)? = null
            val results = mutableListOf<Boolean>()
            val targets = SharePageTargets(LineServices(
                devices = { it(listOf(tablet)) },
                sendPage = { _, address, _, done -> assertEquals(link, address); answer = done },
            ), { valid }, { it() })
            targets.devices {}
            targets.send(tablet, link, "One") { results.add(it) }
            assertTrue(results.isEmpty())
            valid = !leave
            checkNotNull(answer)(leave)
            checkNotNull(answer)(true)
            assertEquals(if (leave) emptyList() else listOf(false), results)
        }
    }

    @Test fun tutorReceivesOnlyTheChosenPageAndOneLiveUndo() {
        for (accepted in listOf(false, true)) for (stay in listOf(false, true)) {
            var valid = true
            var undos = 0
            var requests = 0
            val targets = SharePageTargets(LineServices(
                giveToTutor = { note: TutorNote, done ->
                    requests++
                    assertEquals(listOf("One" to clean), note.pages)
                    assertNull(note.words)
                    assertNull(note.file)
                    done(if (accepted) Undo { undos++ } else null)
                },
            ), { valid }, { it() })
            assertTrue(targets.tutorAvailable)
            var notices = 0
            targets.give(clean, "One") { receipt ->
                notices++
                assertEquals(accepted, receipt != null)
                valid = stay
                receipt?.undo()
                receipt?.undo()
            }
            targets.give(link, "Two") { fail() }
            assertEquals(1, requests)
            assertEquals(1, notices)
            assertEquals(if (accepted && stay) 1 else 0, undos)
        }
    }
}
