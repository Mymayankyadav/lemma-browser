// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.approvals.look.Undo

class PdfHandoffTest {
    @Test fun onlyOneIntakeAndUndoWithAnActualReceipt() {
        var sends = 0
        var withdrawals = 0
        var notes = 0
        val action = PdfHandoff { true }
        val give: ((Undo?) -> Unit) -> Unit = { done ->
            sends++
            done(Undo { withdrawals++ })
            done(Undo { fail("a duplicate completion cannot replace the receipt") })
        }
        assertTrue(action.give(give) { notes++; it.undo(); it.undo() })
        assertFalse(action.give(give) { fail("duplicate note") })
        assertEquals(1, sends)
        assertEquals(1, notes)
        assertEquals(1, withdrawals)
    }

    @Test fun noReceiptOrStaleIdentityMeansNoSuccessOrWithdrawal() {
        assertTrue(PdfHandoff { true }.give({ it(null) }) { fail("an intake is not a receipt") })
        var current = false
        val action = PdfHandoff { current }
        assertFalse(action.give({ fail("wrong owner") }) { fail("wrong owner") })
        current = true
        lateinit var finish: (Undo?) -> Unit
        assertTrue(action.give({ finish = it }) { fail("owner changed") })
        current = false
        finish(Undo { fail("late withdrawal") })
        current = true
        finish(Undo { fail("old page revival") })
        lateinit var undo: Undo
        assertTrue(PdfHandoff { current }.give({ it(Undo { fail("old account") }) }) { undo = it })
        current = false
        undo.undo()
    }
}
