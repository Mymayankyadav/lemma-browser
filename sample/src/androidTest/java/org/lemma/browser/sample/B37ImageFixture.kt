// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.AlertDialog
import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.lemma.browser.lookups.ImageExifReader
import org.lemma.browser.lookups.ProvenanceRun
import org.lemma.browser.shell.provenance.ProvenanceImages

object B37ImageFixture {
    /** Two synthetic callers of the installed canary action, pending the B34 Companion join. */
    internal fun showEntries(activity: Activity, find: () -> Unit) {
        AlertDialog.Builder(activity).setTitle("Ask about this image")
            .setItems(arrayOf("Where is this from", "Image")) { _, _ -> find() }.show()
    }

    @JvmStatic
    fun reencode(instrumentation: Instrumentation) {
        val original = instrumentation.context.assets.open("synthetic-gps.jpg").use { it.readBytes() }
        check(ImageExifReader.read(original.inputStream())?.software == "Synthetic Editor")
        val bitmap = checkNotNull(BitmapFactory.decodeByteArray(original, 0, original.size))
        val larger = Bitmap.createScaledBitmap(bitmap, 2500, 1875, true)
        try {
            val jpeg = checkNotNull(ProvenanceImages.forChat(larger))
            check(jpeg.size in 1..ProvenanceRun.MAX_JPEG_BYTES)
            check(ImageExifReader.read(jpeg.inputStream()) == null)
            val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, dimensions)
            check(dimensions.outMimeType == "image/jpeg" && dimensions.outWidth == 1600 && dimensions.outHeight == 1200)
        } finally {
            larger.recycle()
            bitmap.recycle()
        }
    }
}
