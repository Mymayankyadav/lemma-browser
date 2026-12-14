// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.agent.DriveKey
import org.lemma.browser.agent.keys.KeyInput

object KeyInputTest {
    @JvmStatic fun main(args: Array<String>) {
        val codes = mapOf(
            DriveKey.ENTER to 66, DriveKey.ESCAPE to 111, DriveKey.TAB to 61, DriveKey.SHIFT_TAB to 61,
            DriveKey.BACKSPACE to 67, DriveKey.DELETE to 112, DriveKey.ARROW_UP to 19, DriveKey.ARROW_DOWN to 20,
            DriveKey.ARROW_LEFT to 21, DriveKey.ARROW_RIGHT to 22, DriveKey.HOME to 122, DriveKey.END to 123,
            DriveKey.PAGE_UP to 92, DriveKey.PAGE_DOWN to 93, DriveKey.SPACE to 62,
        )
        check(codes.keys == DriveKey.entries.toSet())
        for ((key, code) in codes) {
            val strokes = KeyInput.plan(key, 10)
            check(strokes.size == 10)
            check(strokes.all { it.keyCode == code && it.metaState == if (key == DriveKey.SHIFT_TAB) 1 else 0 })
            check(strokes.map { it.offsetMillis } == (0L..720L step 80L).toList())
            check(KeyInput.plan(key, 1).single().offsetMillis == 0L)
        }
        check(runCatching { KeyInput.plan(DriveKey.ENTER, 0) }.isFailure)
        check(runCatching { KeyInput.plan(DriveKey.ENTER, 11) }.isFailure)
    }
}
