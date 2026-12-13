// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.app.AlertDialog
import org.lemma.browser.shell.chrome.v12AlertSheet
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.Gravity
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import org.lemma.browser.agent.CompanionJpeg
import org.lemma.browser.shell.R

/** Both previews read the exact sanitized bytes held by the local draft and later used by Send. */
internal class CompanionPhotoChip(context: Context, private val photo: CompanionJpeg, remove: () -> Unit) : LinearLayout(context) {
    private var thumbnail: Bitmap? = null
    private var preview: android.app.Dialog? = null
    private val image = ImageView(context).apply {
        id = R.id.companion_photo_thumbnail
        contentDescription = context.getString(R.string.companion_preview_photo)
        scaleType = ImageView.ScaleType.FIT_CENTER
        isFocusable = true
        setOnClickListener { showPreview() }
    }
    private val dismiss = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        text = context.getString(R.string.companion_photo) + "  ×"
        contentDescription = context.getString(R.string.companion_remove, context.getString(R.string.companion_photo))
        isAllCaps = false
        minHeight = context.dp(48)
        setOnClickListener { remove() }
    }

    init {
        id = R.id.companion_photo_chip
        gravity = Gravity.CENTER_VERTICAL
        addView(image, LayoutParams(context.dp(80), context.dp(80)))
        addView(dismiss)
    }

    fun setEditable(editable: Boolean) { dismiss.isEnabled = editable }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (maxOf(photo.width, photo.height) / inSampleSize > context.dp(160)) inSampleSize *= 2
        }
        thumbnail = BitmapFactory.decodeByteArray(photo.bytes, 0, photo.bytes.size, options)
        image.setImageBitmap(thumbnail)
    }

    private fun showPreview() {
        if (preview != null || !isAttachedToWindow) return
        val bitmap = BitmapFactory.decodeByteArray(photo.bytes, 0, photo.bytes.size) ?: return
        val full = ImageView(context).apply {
            id = R.id.companion_photo_preview
            contentDescription = context.getString(R.string.companion_photo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            setImageBitmap(bitmap)
        }
        val activity = generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
            .filterIsInstance<android.app.Activity>().firstOrNull()
        // B45: the v12 look shows the photo in a v12 sheet; the earlier look keeps its dialog.
        val dialog: android.app.Dialog = if (activity != null && BrowserChromePreferences(context).v12Look) {
            v12AlertSheet(activity, context.getString(R.string.companion_photo), view = full,
                positive = context.getString(android.R.string.ok) to {})
        } else {
            AlertDialog.Builder(context).setTitle(R.string.companion_photo).setView(full)
                .setPositiveButton(android.R.string.ok, null).create()
        }
        dialog.setOnDismissListener {
            full.setImageDrawable(null)
            bitmap.recycle()
            if (preview === dialog) preview = null
        }
        preview = dialog
        dialog.show()
    }

    override fun onDetachedFromWindow() {
        preview?.dismiss()
        image.setImageDrawable(null)
        thumbnail?.recycle()
        thumbnail = null
        super.onDetachedFromWindow()
    }
}
