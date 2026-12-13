// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12Palette
import org.lemma.browser.shell.chrome.v12Chip
import java.io.ByteArrayOutputStream

/** Use the already-sanitized capture labels, not URL or page content as a chip title. */
internal fun sentAttachmentLabels(context: Context, staged: Map<CompanionChip, List<CaptureDraft>>): Map<CompanionChip, String> =
    staged.mapNotNull { (chip, drafts) ->
        val draft = drafts.singleOrNull() ?: return@mapNotNull null
        val name = when (chip) {
            CompanionChip.ANOTHER_TAB -> draft.safeTitle
            CompanionChip.ELEMENT -> draft.elementNames.values.firstOrNull().orEmpty()
            CompanionChip.DRAWING -> draft.drawing?.attachment?.let {
                context.getString(R.string.b47e_drawing_detail, it.markCount, it.elements.size)
            }.orEmpty()
            else -> ""
        }.filterNot { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }.limitCharacters(80)
        name.takeIf(String::isNotBlank)?.let { chip to it }
    }.toMap()

/** Store a small copy of the already-redacted drawing, never a fresh screenshot or the underlying draft. */
internal fun sentDrawingPreview(drafts: List<CaptureDraft>): ByteArray? {
    val bytes = drafts.firstOrNull { it.drawing != null }?.jpeg?.bytes ?: return null
    return runCatching {
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = 4 }) ?: return null
        try {
            ByteArrayOutputStream().use { output ->
                if (bitmap.compress(Bitmap.CompressFormat.JPEG, 75, output)) output.toByteArray() else null
            }
        } finally { bitmap.recycle() }
    }.getOrNull()
}

internal fun ownerAttachmentChips(context: Context, palette: V12Palette, message: CompanionMessage): LinearLayout =
    LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        for (chip in message.chips) {
            val row = LinearLayout(context).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
            if (chip == CompanionChip.DRAWING) message.drawingPreview?.let { bytes ->
                row.addView(ImageView(context).apply {
                    setImageBitmap(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    contentDescription = context.getString(R.string.b35_drawing_thumbnail)
                }, LinearLayout.LayoutParams(context.dp(48), context.dp(48)))
            }
            row.addView(TextView(context).apply {
                text = message.attachmentLabels[chip] ?: context.getString(
                    if (chip == CompanionChip.WHOLE_PAGE) R.string.b47e_this_page else chip.label())
                v12Chip(palette, on = true)
            })
            addView(row)
        }
    }
