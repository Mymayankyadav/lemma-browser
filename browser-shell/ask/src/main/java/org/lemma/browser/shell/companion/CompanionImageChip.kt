// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.Gravity
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import org.lemma.browser.agent.CompanionJpeg
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12Palette
import org.lemma.browser.shell.chrome.v12Chip

/** Display text only; do not copy picker names into the capture or outgoing turn. */
internal fun composerChipLabel(context: Context, chip: CompanionChip, drafts: List<CaptureDraft>, displayName: String?): String {
    if (drafts.any(CaptureDraft::selectionCut)) return context.getString(R.string.companion_cut)
    val named = when (chip) {
        CompanionChip.ELEMENT -> displayName ?: drafts.singleOrNull()?.text
        CompanionChip.ANOTHER_TAB -> drafts.singleOrNull()?.let { it.safeTitle.ifBlank { it.safeUrl } }
        else -> null
    }?.replace(Regex("\\s+"), " ")?.filterNot { it.isISOControl() }?.trim()?.limitCharacters(60)
    return named?.takeIf(String::isNotBlank) ?: context.getString(when (chip) {
        CompanionChip.WHOLE_PAGE -> R.string.b47d_this_page
        CompanionChip.ELEMENT -> R.string.b47d_part_page
        else -> chip.label()
    })
}

/** The preview is decoded solely from the already redacted local JPEG that Send would use. */
internal class CompanionImageChip(
    context: Context, palette: V12Palette, private val photo: CompanionJpeg, label: String, remove: () -> Unit,
) : LinearLayout(context) {
    private var thumbnail: Bitmap? = null
    private val image = ImageView(context).apply {
        contentDescription = context.getString(R.string.b47d_image_preview)
        scaleType = ImageView.ScaleType.FIT_CENTER
    }
    private val dismiss = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        text = "$label  ×"
        contentDescription = context.getString(R.string.companion_remove, label)
        isAllCaps = false
        v12Chip(palette, on = true)
        minHeight = context.dp(48)
        minimumHeight = context.dp(48)
        minWidth = context.dp(48)
        minimumWidth = context.dp(48)
        setOnClickListener { remove() }
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        addView(image, LayoutParams(context.dp(48), context.dp(48)))
        addView(dismiss)
    }

    fun setEditable(editable: Boolean) { dismiss.isEnabled = editable }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (maxOf(photo.width, photo.height) / inSampleSize > context.dp(96)) inSampleSize *= 2
        }
        thumbnail = BitmapFactory.decodeByteArray(photo.bytes, 0, photo.bytes.size, options)
        image.setImageBitmap(thumbnail)
    }

    override fun onDetachedFromWindow() {
        image.setImageDrawable(null)
        thumbnail?.recycle()
        thumbnail = null
        super.onDetachedFromWindow()
    }
}
