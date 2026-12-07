// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import org.lemma.browser.agent.RequestApprovalLease

/** Exposes the native lease boundary to the sample's JVM tests. */
object PasskeyReleaseFixture {
    data class Grant(val expiresAtMs: Long, val remainingMs: Long)

    fun bind(lease: RequestApprovalLease, requestId: String) = lease.bindReleaseScreening(requestId)

    fun authorize(lease: RequestApprovalLease, requestId: String, sourceVisible: Boolean, cropProof: String): Grant? =
        lease.authorizeScreenedRelease(requestId, sourceVisible, cropProof)?.let { Grant(it.expiresAtMs, it.remainingMs) }

    fun wasAuthorized(lease: RequestApprovalLease) = lease.releaseWasAuthorized()

    fun hasVisibleSource(lease: RequestApprovalLease) = lease.hasVisibleSource()
}
