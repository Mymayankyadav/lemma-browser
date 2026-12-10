// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import android.os.Bundle
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import org.lemma.browser.guard.GuardChannel

/** Stages one consented JPEG locally and votes only once when BF3 holds the actual outbound request. */
internal class ProvenanceLensUpload(
    private val client: ProvenanceServiceClient,
    private val policy: ProvenancePublisherPolicy?,
) : LensUpload {
    private val used = AtomicBoolean()

    override fun send(jpeg: ByteArray): CompletableFuture<URI?> {
        if (!used.compareAndSet(false, true) || !LensUploadPermit.isJpeg(jpeg)) {
            return CompletableFuture.completedFuture(null)
        }
        val permit = LensUploadPermit(jpeg) { policy?.permitsLensUploadAfterTap() == true }
        val result = CompletableFuture<URI?>()
        result.whenComplete { _, _ -> permit.close() }
        val authority = GuardChannel { code, payload ->
            when (code) {
                GuardChannel.EVALUATE -> Bundle().apply {
                    putBoolean("allowed", when (payload.getString("phase")) {
                        "prepare" -> permit.prepare()
                        "release" -> permit.release()
                        else -> false
                    })
                }
                GuardChannel.TEXT_PAGE -> permit.next(payload.getInt("offset", -1))?.let { bytes ->
                    Bundle().apply { putByteArray("jpeg", bytes) }
                }
                else -> null
            }
        }
        io.execute {
            try {
                if (!permit.permits()) { result.complete(null); return@execute }
                val answers = InetAddress.getAllByName("lens.google.com")
                if (answers.isEmpty() || answers.any { !isPublicPeer(it.address) } || !permit.permits()) {
                    result.complete(null)
                    return@execute
                }
                val input = Bundle().apply {
                    putByteArray("peer", answers.first().address)
                    putBinder("authority", authority)
                    putInt("length", permit.length)
                }
                val request = client.execute("upload", input)
                result.whenComplete { _, _ -> if (result.isCancelled) request.cancel(false) }
                request.whenComplete { receipt, _ -> result.complete(LensUploadPermit.receipt(receipt?.optString("receipt"))) }
            } catch (_: Exception) {
                result.complete(null)
            }
        }
        return result
    }

    private companion object {
        val io = Executors.newSingleThreadExecutor()
    }
}
