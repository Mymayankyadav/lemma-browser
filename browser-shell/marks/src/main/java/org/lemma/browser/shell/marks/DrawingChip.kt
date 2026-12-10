// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.marks

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import org.lemma.browser.shell.R
import org.lemma.browser.shell.companion.DrawingAttachment

/** The B34 composer can read [expanded] when the owner sends the Drawing chip. */
class DrawingChip(
    context: Context,
    val attachment: DrawingAttachment,
    initialExpanded: Boolean,
    private val resize: (Boolean) -> Unit,
    remove: () -> Unit,
) : LinearLayout(context) {
    constructor(context: Context, attachment: DrawingAttachment, remove: () -> Unit) :
        this(context, attachment, false, {}, remove)

    var expanded: Boolean = initialExpanded
        private set
    private var thumbnail: Bitmap? = null
    private val image = ImageView(context).apply {
        contentDescription = resources.getString(R.string.b35_drawing_thumbnail)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
    }
    private val toggle = Button(context).apply {
        isAllCaps = false
        setOnClickListener {
            expanded = !expanded
            render()
            resize(expanded)
        }
    }
    private val dismiss = Button(context).apply {
        text = "✕"
        contentDescription = resources.getString(R.string.b35_remove_drawing)
        setOnClickListener { remove() }
    }

    init {
        id = R.id.b35_drawing_chip
        val size = (48 * resources.displayMetrics.density).toInt()
        addView(image, LayoutParams(size, size))
        addView(toggle, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(dismiss)
        render()
    }

    fun setEditable(editable: Boolean) {
        toggle.isEnabled = editable
        dismiss.isEnabled = editable
    }

    private fun render() {
        toggle.text = resources.getQuantityString(R.plurals.b35_drawing_chip, attachment.markCount, attachment.markCount)
        toggle.contentDescription = toggle.text.toString() + " · " + resources.getString(
            if (expanded) R.string.b35_drawing_crop else R.string.b35_drawing_whole_screen,
        )
        val jpeg = attachment.image(expanded).jpeg
        val options = BitmapFactory.Options().apply { inSampleSize = 4 }
        image.setImageDrawable(null)
        thumbnail?.recycle()
        thumbnail = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
        image.setImageBitmap(thumbnail)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (thumbnail == null) render()
    }

    override fun onDetachedFromWindow() {
        image.setImageDrawable(null)
        thumbnail?.recycle()
        thumbnail = null
        super.onDetachedFromWindow()
    }
}
