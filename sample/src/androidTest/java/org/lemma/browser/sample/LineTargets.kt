// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

/** Phone measurements are dp at 320 dpi. Synthetic example text is independent of the owner's captures. */
internal object LineTargets {
    data class Box(
        val name: String, val x: Float, val y: Float, val width: Float, val height: Float,
        val day: Int? = null, val night: Int? = day, val size: Int? = null, val line: Int? = null,
        val weight: Int? = null,
    )

    val page = listOf(
        Box("test.example", 12f, 764f, 366f, 60f, 0xff12312f.toInt(), 0xfff2f6ec.toInt()),
        Box("Bring an assistant to this page", 18f, 766f, 48f, 56f),
        Box("test.example", 66f, 766f, 164f, 56f),
        Box("This page is personal. Switch to Private", 230f, 766f, 48f, 56f),
        Box("10 pages open", 278f, 766f, 48f, 56f),
        Box("Page menu", 326f, 766f, 48f, 56f),
    )
    val editor = Box("Example", 32f, 469f, 326f, 28f,
        0xfff2f6ec.toInt(), 0xff12312f.toInt(), 18, 28, 400)
    val sheetRow = Box("Example", 20f, 0f, 350f, 62f)
    val sheetTitle = Box("Example", 78f, 19.5f, 292f, 23f,
        0xff12312f.toInt(), 0xfff2f6ec.toInt(), 18, 23, 600)
    val moreRow = Box("Example", 20f, 0f, 350f, 54f)
    val moreTitle = Box("Example", 78f, 15.5f, 292f, 23f,
        0xff12312f.toInt(), 0xfff2f6ec.toInt(), 18, 23, 600)
}
