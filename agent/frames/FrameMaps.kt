// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.frames

import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.FrameReceiver
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.classify.ProviderOrigins
import java.net.URI
import java.util.Locale

/**
 * Staged routing metadata only. A route is not authority to perform input:
 * the caller must establish a current authenticated sender, the parent/child
 * embedding proof and both documents' redaction proofs, then use the ordinary
 * classified runner, site rules and request guard.
 */
internal object FrameMaps {
    const val READ_TIMEOUT_MS = 300L

    data class Document(val frameId: Long, val documentId: String, val origin: String) {
        init {
            require(FrameReceiver.childId(frameId) != null && documentId.isNotBlank() && canonicalOrigin(origin) == origin)
        }
    }

    data class Target(val top: ElementRef, val local: ElementRef, val document: Document)

    /**
     * Local refs from different documents can repeat. Top refs cannot repeat
     * within one snapshot. Reject ambiguous bindings rather than picking one.
     */
    class Snapshot(val id: String, targets: Collection<Target>) {
        private val byRef = targets.associateBy { it.top }

        init {
            require(targets.all { it.top.snapshotId == id } && byRef.size == targets.size)
            require(targets.map { it.document to it.local }.toSet().size == targets.size)
        }

        /** A reconnect/navigation must use a new authenticated document identity. */
        fun resolve(
            ref: ElementRef,
            activeTopSnapshot: String,
            activeDocument: Document,
            activeLocalSnapshot: String,
        ): Target? {
            if (activeTopSnapshot != id || ref.snapshotId != id) return null
            return byRef[ref]?.takeIf {
                it.document == activeDocument && it.local.snapshotId == activeLocalSnapshot
            }
        }
    }

    /** The log line of a refused step. Only the page script's fixed words and a distance pass, never a page's text. */
    fun refusalLine(operation: String, stage: String, detail: String): String {
        val reason = when {
            stage !in refusalStages -> ""
            stage == "geometry" && refusalDetail.matches(detail) -> " (frame $stage: $detail)"
            else -> " (frame $stage)"
        }
        return "Input proof refused at $operation$reason"
    }

    /** Whether a proof was refused only because the frame or its target moved, or because the frame did not answer. */
    fun proofLost(stage: String, detail: String): Boolean =
        stage == "no-answer" || stage == "geometry" && refusalDetail.matches(detail) && movedDetail.containsMatchIn(detail)

    private val refusalStages = setOf("child-proof", "boundary", "lease", "hit", "geometry", "no-answer")
    private val movedDetail = Regex(", moved (?!0\\.0 )")
    private val refusalDetail =
        Regex("(?:frame box|frame identity|hit test|visible target|outer frame)(?:, moved [0-9]{1,6}\\.[0-9] px)?")

    /**
     * Provider frames always hand off, regardless of the step kind. Null
     * means only that this additional restriction did not decide the step;
     * it MUST NOT be interpreted as an Allow or bypass the existing policy.
     */
    fun providerRestriction(origin: String): StepPermission? {
        if (canonicalOrigin(origin) != origin) return StepPermission.Block
        return if (ProviderOrigins.isProvider(origin)) {
            ProviderOrigins.handoff(origin) ?: StepPermission.Block
        } else null
    }

    private fun canonicalOrigin(value: String): String? {
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        val scheme = uri.scheme ?: return null
        val host = uri.host ?: return null
        if (scheme !in setOf("https", "http") || uri.rawUserInfo != null ||
            !uri.rawPath.isNullOrEmpty() || uri.rawQuery != null || uri.rawFragment != null ||
            uri.port == 0 || uri.port > 65535) return null
        val defaultPort = if (scheme == "https") 443 else 80
        val port = uri.port.takeUnless { it == -1 || it == defaultPort }
        return "$scheme://${host.lowercase(Locale.ROOT)}" + (port?.let { ":$it" } ?: "")
    }
}
