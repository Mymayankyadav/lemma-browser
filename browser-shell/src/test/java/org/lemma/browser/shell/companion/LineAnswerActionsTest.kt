// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.approvals.look.TutorNote
import org.lemma.browser.approvals.look.Undo

class LineAnswerActionsTest {
    @Test fun oneRequestWaitsForAnAppliedMarkOrTwentySeconds() {
        var now = 100L
        val where = MarkQuestion<Any> { now }
        val answer = Any()
        assertTrue(where.begin(answer))
        assertFalse(where.begin(answer))
        now += 19_999
        assertEquals(MarkQuestion.State.WAITING, where.state(answer))
        now++
        assertEquals(MarkQuestion.State.MISSED, where.state(answer))
        assertTrue(where.begin(answer))
        where.clear()
        assertEquals(MarkQuestion.State.READY, where.state(answer))
    }

    @Test fun aDraftIsPreparedOnlyOnceAndNeverForAReplacementRecipient() {
        val open = mutableListOf<String>()
        val words = "This video can’t be saved here: the site streams it in pieces. Is there a copy that may be saved, from its maker or an archive?"
        var listener = 1
        val first = CopyQuestion({ listener == 1 }, open::add)
        assertTrue(open.isEmpty())
        assertFalse(first.open(" "))
        assertTrue(first.open(words))
        assertFalse(first.open(words))
        val stale = CopyQuestion({ listener == 1 }, open::add)
        listener++
        assertFalse(stale.open(words))
        assertEquals(listOf(words), open)
    }

    @Test fun onlyAConfirmedStudyWriteNavigatesAndItGivesExactlyTheSourceAndAnswer() {
        val given = mutableListOf<TutorNote>()
        val destinations = mutableListOf<String>()
        val note = TutorNote(listOf("Rivers" to "https://river.example/current"), "The river slows here.")
        var current = true
        lateinit var reply: (Undo?) -> Unit
        lateinit var undo: Undo
        fun request() = StudyAnswer(note, { current }, { value, done -> given.add(value); reply = done }) { place, receipt ->
            destinations.add(place)
            undo = receipt
        }
        val first = request()
        first.take()
        first.take()
        assertEquals(listOf(note), given)
        assertTrue(destinations.isEmpty())
        reply(null)
        reply(Undo {})
        assertTrue(destinations.isEmpty())
        request().take()
        current = false
        reply(Undo {})
        request().take()
        assertEquals(2, given.size)
        assertTrue(destinations.isEmpty())
        current = true
        request().take()
        var deleted = 0
        reply(Undo { deleted++ })
        reply(Undo { deleted++ })
        assertEquals(listOf("study"), destinations)
        undo.undo()
        undo.undo()
        assertEquals(1, deleted)
    }
}
