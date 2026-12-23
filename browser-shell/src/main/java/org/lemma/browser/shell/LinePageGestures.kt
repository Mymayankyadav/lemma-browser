// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import kotlin.math.abs
import kotlin.math.roundToInt

/** The header drag and text adjustment are mutually exclusive for the lifetime of a touch. */
internal class LinePageGestures {
    class Target(
        val current: () -> Boolean,
        val atTop: () -> Boolean,
        val textSize: Int,
        val classify: (FloatArray, (Boolean) -> Unit) -> Boolean,
        val reload: () -> Unit,
        val resize: (Int) -> Unit,
    )

    companion object {
        const val DISTANCE = 64f

        fun pull(x: Float, y: Float, startedAtTop: Boolean, stillAtTop: Boolean): Float {
            if (!startedAtTop || !stillAtTop || y <= 0f || y < abs(x) * 1.5f) return 0f
            return (y / DISTANCE).coerceAtMost(1f)
        }

        fun size(initial: Int, span: Float, current: Float): Int {
            if (!span.isFinite() || span <= 0f || !current.isFinite() || current <= 0f) return initial
            val percent = initial * current / span
            return (percent / 10f).roundToInt().coerceIn(9, 20) * 10
        }
    }
}
