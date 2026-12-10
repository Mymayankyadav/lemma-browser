// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.content.ComponentName
import android.content.Context
import android.os.Binder
import android.os.Bundle
import android.os.Process
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.lemma.browser.guard.AuditDestination
import org.lemma.browser.guard.GuardChannel
import org.lemma.browser.guard.NetworkAudit
import org.lemma.browser.guard.NetworkAuditPhase
import org.lemma.browser.lookups.ProvenanceProtocol
import org.lemma.browser.lookups.ProvenanceServiceClient

/** Exercise the real same-UID service boundary. Both destinations are refused before network release. */
object ProvenanceReadFixture {
    @JvmStatic
    fun verify(context: Context) {
        val component = ComponentName(context.packageName, ProvenanceProtocol.SERVICE)
        @Suppress("DEPRECATION")
        val registration = context.packageManager.getServiceInfo(component, 0)
        check(!registration.exported && registration.processName == "${context.packageName}:lemma_provenance")
        val released = AtomicInteger()
        val client = ProvenanceServiceClient(context, AuditDestination("b37-read-fixture", NetworkAudit {
            if (it.phase == NetworkAuditPhase.PRE_RELEASE) released.incrementAndGet()
        }))
        val ownerCalls = AtomicInteger()
        val remotePid = AtomicInteger()
        val revoked = GuardChannel { code, _ ->
            if (code != GuardChannel.EVALUATE) null else {
                remotePid.set(Binder.getCallingPid())
                ownerCalls.incrementAndGet()
                Bundle().apply { putBoolean("allowed", false) }
            }
        }
        fun denied(kind: String, peer: ByteArray) {
            val input = Bundle().apply {
                putString("address", if (kind == "image") "https://images.example.com/fixture.jpg"
                    else "https://creator.example.com/catalogue")
                putString("extraction", if (kind == "image") "{}" else """{"imageProvenance":"publisher"}""")
                putByteArray("peer", peer)
                putBinder("readRule", revoked)
            }
            try {
                client.execute(kind, input).get(35, TimeUnit.SECONDS)
                error("An inadmissible provenance read returned data")
            } catch (failure: ExecutionException) {
                check(failure.cause is IllegalStateException)
            }
            check(released.get() == 0)
        }
        for (kind in listOf("image", "publisher")) {
            val before = ownerCalls.get()
            denied(kind, byteArrayOf(127, 0, 0, 1))
            check(ownerCalls.get() == before)
            denied(kind, byteArrayOf(93, 184.toByte(), 216.toByte(), 34))
            check(ownerCalls.get() == before + 1)
            check(remotePid.get() > 0 && remotePid.get() != Process.myPid())
        }
    }
}
