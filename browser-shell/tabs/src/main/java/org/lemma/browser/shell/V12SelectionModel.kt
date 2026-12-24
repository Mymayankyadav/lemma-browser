// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

/**
 * B43 · the text selection bar of frame v9-b08: an inverse card (radius 12) with the actions four to a row, 13.5 text,
 * Ask in the accent, a faint line between the rows. Every action stays one tap away: the frame's "···" overflow is not
 * used, so Define, Share and Select all (and any extension row) follow Make a card in further cells.
 */
internal object V12SelectionBar {
    const val WIDTH = 330
    const val COLUMNS = 4
    const val CELL = 44
    const val RADIUS = 12
    const val ELEVATION = 6
    const val TEXT_SP = 13.5f

    /** The frame's snackbar colours: dark by day, light at night, with the accent of each for Ask. */
    data class Colors(val fill: Int, val text: Int, val ask: Int)

    val DAY = Colors(0xFF2B2A28.toInt(), 0xFFF5F3EF.toInt(), 0xFFE993B2.toInt())
    val NIGHT = Colors(0xFFF2EFE7.toInt(), 0xFF1D1D1B.toInt(), 0xFFA8476D.toInt())

    /** rgb(128 128 128 / 30 %), the frame's line between the rows. */
    const val DIVIDER = 0x4D808080

    fun colors(night: Boolean): Colors = if (night) NIGHT else DAY

    /** The frame's order: Copy, Search, Ask, Explain, then Translate, Highlight, Make a card; the rest keep theirs. */
    private val frameOrder = listOf(
        MenuIds.SelectionCopy, MenuIds.SelectionSearch, MenuIds.SelectionAsk, MenuIds.SelectionExplain,
        MenuIds.SelectionTranslate, MenuIds.Highlight, MenuIds.MakeCard,
    )

    fun order(ids: List<String>): List<String> =
        ids.sortedBy { id -> frameOrder.indexOf(id).let { if (it < 0) frameOrder.size else it } }

    fun rows(ids: List<String>): List<List<String>> = order(ids).chunked(COLUMNS)

    /** The bar's width: the frame's 330, never wider than the page leaves. */
    fun width(available: Int, density: Float): Int {
        val frame = (WIDTH * density).toInt()
        return if (available <= 0) frame else minOf(frame, available)
    }
}

/** Bounds in the visible page, inclusive. The card never overlaps the selected lines. */
internal fun answerSlot(page: Int, top: Int, bottom: Int, minimum: Int): IntRange? {
    if (page < 3 || bottom < top) return null
    val below = page - bottom.coerceIn(0, page)
    val above = top.coerceIn(0, page)
    val limit = (page * 0.4).toInt()
    val height = minOf(limit, if (below >= minimum || above == 0) below else above)
    if (height <= 0) return null
    return if (below >= minimum || above == 0) page - height until page else 0 until height
}
