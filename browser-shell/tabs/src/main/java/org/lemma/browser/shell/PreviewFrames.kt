// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.graphics.Bitmap

/**
 * B45: a page frame the compositor has not painted yet is entirely black or transparent. It is sampled on a grid
 * (a real page, even a dark one, has some other pixel) so it is never kept as a tab thumbnail.
 */
internal fun isUncomposed(sample: (Int) -> Int, count: Int): Boolean {
    if (count <= 0) return false
    for (index in 0 until count) if (sample(index) and 0x00FFFFFF != 0) return false
    return true
}

internal const val PREVIEW_GRID = 24

internal fun Bitmap.isUncomposed(): Boolean {
    if (width == 0 || height == 0) return false
    return isUncomposed({ index ->
        val x = (index % PREVIEW_GRID) * (width - 1) / (PREVIEW_GRID - 1)
        val y = (index / PREVIEW_GRID) * (height - 1) / (PREVIEW_GRID - 1)
        getPixel(x, y)
    }, PREVIEW_GRID * PREVIEW_GRID)
}
