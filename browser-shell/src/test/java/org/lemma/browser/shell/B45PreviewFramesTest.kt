// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** B45 · a frame taken before the compositor painted is black, and must not become the tab thumbnail. */
class B45PreviewFramesTest {
    @Test fun anAllBlackOrTransparentFrameIsUncomposed() {
        assertTrue(isUncomposed({ 0xFF000000.toInt() }, PREVIEW_GRID * PREVIEW_GRID))
        assertTrue(isUncomposed({ 0 }, 16))
    }

    @Test fun aDarkPageWithAnyPaintedPixelIsAThumbnail() {
        assertFalse(isUncomposed({ if (it == 77) 0xFF101010.toInt() else 0xFF000000.toInt() }, PREVIEW_GRID * PREVIEW_GRID))
        assertFalse(isUncomposed({ 0xFFFFFFFF.toInt() }, 16))
    }

    @Test fun anEmptyFrameIsNotJudged() {
        assertFalse(isUncomposed({ 0 }, 0))
    }
}
