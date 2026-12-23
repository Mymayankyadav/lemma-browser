// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.autofill

import org.junit.Assert.*
import org.junit.Test

class PhoneBoxesTest {
    @Test fun aSheetIsTiedToTheExactFillAndConsumedOnlyOnce() {
        val form = PhoneBoxes()
        assertEquals(PhoneBoxes.Change.SHOW, form.receive(1, 2, "filled"))
        assertTrue(form.choose(1, "clear"))
        assertFalse(form.choose(1, "clear"))
        assertFalse(form.choose(1, "another"))
        assertEquals(PhoneBoxes.Change.DISMISS, form.receive(2, 0, "changed"))
        assertNull(form.receive(1, 2, "filled"))
        assertFalse(form.choose(2, "next"))
    }

    @Test fun ownerEditsRetirePreviousPermissionEvenWhileAnotherBoxIsMarked() {
        val form = PhoneBoxes()
        form.receive(3, 2, "filled")
        assertEquals(PhoneBoxes.Change.DISMISS, form.receive(4, 1, "changed"))
        assertFalse(form.choose(3, "clear"))
        assertFalse(form.choose(4, "clear"))
        assertEquals(PhoneBoxes.Change.SHOW, form.receive(5, 2, "filled"))
        assertFalse(form.choose(4, "another"))
        assertTrue(form.choose(5, "good"))
        assertFalse(form.choose(5, "clear"))
    }

    @Test fun onlyAnExplicitAnotherAndAMatchingRefocusCanAskAndroid() {
        val form = PhoneBoxes()
        assertEquals(PhoneBoxes.Change.DISMISS, form.receive(1, 2, "request"))
        form.receive(2, 2, "filled")
        assertTrue(form.choose(2, "another"))
        assertEquals(PhoneBoxes.Change.DISMISS, form.receive(3, 1, "request"))
        form.receive(4, 2, "filled")
        assertTrue(form.choose(4, "another"))
        assertEquals(PhoneBoxes.Change.REQUEST, form.receive(5, 2, "request"))
        assertNull(form.receive(5, 2, "request"))
        assertEquals(PhoneBoxes.Change.DISMISS, form.receive(6, 2, "request"))
    }

    @Test fun malformedRepliesAndASecondDocumentCannotInvokeOldActions() {
        val form = PhoneBoxes()
        assertNull(form.receive(0, 0, "filled"))
        assertNull(form.receive(1, -1, "request"))
        assertNull(form.receive(1, 101, "filled"))
        assertNull(form.receive(1, 1, "unknown"))
        form.receive(1, 1, "filled")
        assertFalse(form.choose(1, "submit"))
        assertTrue(form.choose(1, "next"))
        assertFalse(PhoneBoxes().choose(1, "clear"))
    }
}
