// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.features.PrivateSaveDetails

class B49PrivateSaveTest {
    @Test fun sizeIsUnknownWithoutLengthAndFormattedWhenKnown() {
        val unknown = PrivateSaveDetails("image.png", null, true)
        assertEquals("image.png", unknown.name)
        assertTrue(unknown.image)
        assertEquals("Unknown size", unknown.size("Unknown size") { error("No length to format") })
        assertEquals("42 bytes", unknown.copy(bytes = 42).size("Unknown size") { "$it bytes" })
        assertEquals("Unknown size", unknown.copy(bytes = -1).size("Unknown size") { error("Invalid length") })
    }
}
