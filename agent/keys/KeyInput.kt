// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.keys

import org.lemma.browser.agent.DriveKey

/**
 * Platform key plan only; this does not confer dispatch authority.
 * Codes and meta bits are Android KeyEvent constants, kept as integers so the
 * mapping and timing can be checked on the JVM without an Android runtime.
 */
internal object KeyInput {
    data class Stroke(val keyCode: Int, val metaState: Int, val offsetMillis: Long)

    private const val SHIFT_ON = 1
    private const val PRESS_INTERVAL_MS = 80L

    fun plan(key: DriveKey, repeat: Int): List<Stroke> {
        require(repeat in 1..10)
        val code = when (key) {
            DriveKey.ENTER -> 66 // KEYCODE_ENTER
            DriveKey.ESCAPE -> 111 // KEYCODE_ESCAPE
            DriveKey.TAB, DriveKey.SHIFT_TAB -> 61 // KEYCODE_TAB
            DriveKey.BACKSPACE -> 67 // KEYCODE_DEL
            DriveKey.DELETE -> 112 // KEYCODE_FORWARD_DEL
            DriveKey.ARROW_UP -> 19 // KEYCODE_DPAD_UP
            DriveKey.ARROW_DOWN -> 20 // KEYCODE_DPAD_DOWN
            DriveKey.ARROW_LEFT -> 21 // KEYCODE_DPAD_LEFT
            DriveKey.ARROW_RIGHT -> 22 // KEYCODE_DPAD_RIGHT
            DriveKey.HOME -> 122 // KEYCODE_MOVE_HOME
            DriveKey.END -> 123 // KEYCODE_MOVE_END
            DriveKey.PAGE_UP -> 92 // KEYCODE_PAGE_UP
            DriveKey.PAGE_DOWN -> 93 // KEYCODE_PAGE_DOWN
            DriveKey.SPACE -> 62 // KEYCODE_SPACE
        }
        val meta = if (key == DriveKey.SHIFT_TAB) SHIFT_ON else 0
        return List(repeat) { index -> Stroke(code, meta, index * PRESS_INTERVAL_MS) }
    }
}
