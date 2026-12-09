// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.content.Context
import android.os.Bundle
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.lemma.browser.guard.AuditDestination
import org.lemma.browser.guard.GuardChannel
import org.lemma.browser.guard.NetworkAudit
import org.lemma.browser.guard.NetworkAuditPhase
import org.lemma.browser.lookups.ProvenanceServiceClient

/** The real isolated extension stages a synthetic JPEG; the owner denies BF3's held POST before connect. */
object ProvenanceUploadFixture {
    @JvmStatic
    fun verify(context: Context) {
        val released = AtomicInteger()
        val client = ProvenanceServiceClient(context, AuditDestination("b37-upload-fixture", NetworkAudit {
            if (it.phase == NetworkAuditPhase.PRE_RELEASE) released.incrementAndGet()
        }))
        val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xd9.toByte())
        // Exercise both the cold extension startup and its next owner's fresh channel.
        repeat(2) {
            val prepares = AtomicInteger()
            val pages = AtomicInteger()
            val denials = AtomicInteger()
            val owner = GuardChannel { code, payload ->
                when (code) {
                    GuardChannel.EVALUATE -> Bundle().apply {
                        putBoolean("allowed", when (payload.getString("phase")) {
                            "prepare" -> prepares.incrementAndGet() == 1
                            "release" -> {
                                denials.incrementAndGet()
                                false
                            }
                            else -> false
                        })
                    }
                    GuardChannel.TEXT_PAGE -> if (prepares.get() == 1 && pages.incrementAndGet() == 1 &&
                        payload.getInt("offset", -1) == 0) Bundle().apply { putByteArray("jpeg", jpeg) } else null
                    else -> null
                }
            }
            val input = Bundle().apply {
                // Supplying the pin avoids public DNS. No request can reach this peer.
                putByteArray("peer", byteArrayOf(93, 184.toByte(), 216.toByte(), 34))
                putInt("length", jpeg.size)
                putBinder("authority", owner)
            }
            try {
                client.execute("upload", input).get(35, TimeUnit.SECONDS)
                error("Denied Lens POST produced a receipt")
            } catch (failure: ExecutionException) {
                check(failure.cause is IllegalStateException)
            }
            check(prepares.get() == 1 && pages.get() == 1) { "Isolated service did not stage one consented JPEG" }
            check(denials.get() == 1 && released.get() == 0) { "The actual Lens channel did not reach the BF3 hold" }
        }
    }
}
