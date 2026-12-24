// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.PrivateCompanionEvent

class PrivateReplyTest {
    private class Session : PrivateCompanionConnection {
        var reads = 0
        var active = true
        override var answersHere = false
        override fun openCode(): String? {
            reads++
            return if (active) "IAB-CDE" else null
        }
        override fun send(event: PrivateCompanionEvent): Boolean = error("Viewing must not send")
        override fun close() { active = false; answersHere = false }
    }

    @Test fun noCodeBeforeSendOrAfterClose() {
        val session = Session()
        assertNull(PrivateReply.current(session, false).code)
        assertEquals(0, session.reads)
        val state = PrivateReply.current(session, true)
        assertEquals("IAB-CDE", state.code)
        assertFalse(state.toString().contains("IAB-CDE"))
        session.close()
        assertNull(PrivateReply.current(session, true).code)
        assertNull(PrivateReply.current(null, true).code)
        assertFalse(PrivateReply.acceptsAnswer(null, "late reply"))
    }

    @Test fun aCodeIsNeverAnAnswerAndAnExternalReplyNeverAppearsLocally() {
        val session = Session()
        assertFalse(PrivateReply.acceptsAnswer(session, "not here"))
        session.answersHere = true
        assertTrue(PrivateReply.acceptsAnswer(session, "a reply"))
        assertFalse(PrivateReply.acceptsAnswer(session, "  "))
        for (prefix in "IO01") {
            val code = "${prefix}AB-CD2"
            assertEquals(code, PrivateReply.from(code, true).code)
            assertFalse(PrivateReply.acceptsAnswer(session, code))
        }
        for (bad in listOf("ABC-ABC", "OAB-1AB", " IAB-CDE", "IAB-CDE ", "iAB-CDE", "IABC-DE", "IAB-CD\n")) {
            assertNull(PrivateReply.from(bad, true).code)
        }
        session.close()
        assertFalse(PrivateReply.acceptsAnswer(session, "late reply"))
    }
}
