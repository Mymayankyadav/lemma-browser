// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.net.URI
import java.util.concurrent.CompletableFuture
import org.lemma.browser.lookups.ImageMatch
import org.lemma.browser.lookups.ImageSearchEngine
import org.lemma.browser.lookups.ImageExifReader
import org.lemma.browser.lookups.LensUpload
import org.lemma.browser.lookups.ProvenanceDocuments
import org.lemma.browser.lookups.ProvenanceInput
import org.lemma.browser.lookups.ProvenanceRun
import org.lemma.browser.lookups.PublisherEvidence
import org.lemma.browser.shell.provenance.ProvenanceImages

object B37ImageFixture {
    internal fun promptRun(input: ProvenanceInput): ProvenanceRun = ProvenanceRun(input, object : ProvenanceDocuments {
        override fun search(engine: ImageSearchEngine, address: URI): CompletableFuture<List<ImageMatch>> =
            throw AssertionError("Declining the upload must not search")

        override fun allowsPublisher(address: URI): Boolean = false

        override fun readPublisher(address: URI, imageCandidates: Set<URI>): CompletableFuture<PublisherEvidence?> =
            throw AssertionError("Declining the upload must not read a publisher")
    }, LensUpload { throw AssertionError("Declining the upload must not send pixels") })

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
