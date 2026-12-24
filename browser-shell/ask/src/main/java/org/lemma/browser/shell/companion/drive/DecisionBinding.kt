// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import org.lemma.browser.shell.profiles.TabProfileKind
import java.time.Instant

enum class DecisionPresentation {
    WAITING, AWAITING_RECEIPT, CONFIRMED, FAILED, UNCERTAIN, REPLACED, CANCELLED, CHANGED, EXPIRED, DENIED
}

/** Binding is checked against the trusted host's current task and tab, never against message text. */
object DecisionBinding {
    private val digestPattern = Regex("[0-9a-f]{64}")

    fun matches(request: DecisionRequest, snapshot: DriveTaskSnapshot, now: Instant): Boolean {
        if (request.task != snapshot.task || request.task.value.isBlank() || request.ref.value.isBlank() ||
            request.revision <= 0 || !digestPattern.matches(request.digest) ||
            request.tabRef.isBlank() || request.tabVersion <= 0 || request.site.isBlank() || request.endsAt <= now ||
            request.transient != (request.profile == TabProfileKind.PRIVATE) ||
            request.sessionRef.isNullOrBlank() || request.sessionRef != snapshot.sessionRef) return false
        if (request.effect == DecisionEffect.READ_ACCESS && request.profile != TabProfileKind.PERSONAL) return false
        if (request.effect in setOf(DecisionEffect.EXPORT, DecisionEffect.READ_ACCESS) && request.tier != DecisionTier.SCREEN_LOCK) return false
        val tab = snapshot.liveTabs.singleOrNull { it.ref == request.tabRef } ?: return false
        if (tab.profile != request.profile || tab.version != request.tabVersion ||
            tab.site != request.site || tab.field != request.field) return false
        if (request.file != null || request.fileVersion != null || request.fileRef != null) {
            val file = request.fileRef ?: return false
            val version = request.fileVersion ?: return false
            if (file.isBlank() || request.file.isNullOrBlank() || version <= 0 || tab.fileVersions[file] != version) return false
        }
        return true
    }

    fun receiptMatches(request: DecisionRequest, receipt: DriveTaskEvent.Receipt): Boolean =
        receipt.scope.task == request.task && receipt.scope.tabRef == request.tabRef &&
            receipt.scope.profile == request.profile && receipt.scope.transient == request.transient &&
            receipt.scope.sessionRef == request.sessionRef && receipt.ref == request.ref &&
            receipt.revision == request.revision && receipt.digest == request.digest &&
            receipt.file == request.file && receipt.fileVersion == request.fileVersion && receipt.site == request.site &&
            receipt.receiptRef.isNotBlank()

    /** Supersession is checked across the task, even if both revisions are still in the thread. */
    fun current(request: DecisionRequest, snapshot: DriveTaskSnapshot): Boolean {
        val candidates = snapshot.events.filterIsInstance<DriveTaskEvent.Decision>()
            .filter { it.scope.task == request.task && it.request.ref == request.ref }
        val latest = candidates.maxOfOrNull { it.request.revision } ?: return false
        val revision = candidates.filter { it.request.revision == latest }
        return revision.size == 1 && revision.single().request == request
    }

    /** A replaced question may name only the verified next request in this live thread. */
    internal fun replacement(prior: DecisionRequest, live: DriveTaskSnapshot?, now: Instant): DecisionRequest? {
        if (live == null || prior.state != DecisionState.REPLACED || prior.task != live.task ||
            prior.ref.value.isBlank() || prior.revision <= 0 || !digestPattern.matches(prior.digest) ||
            prior.sessionRef.isNullOrBlank() || prior.sessionRef != live.sessionRef) return null
        val events = live.events.filterIsInstance<DriveTaskEvent.Decision>()
        fun bound(item: DriveTaskEvent.Decision): Boolean {
            val scope = item.scope
            return scope.task == prior.task && scope.tabRef == prior.tabRef &&
                scope.profile == prior.profile && scope.sessionRef == prior.sessionRef &&
                scope.transient == prior.transient && (scope.generation == null || scope.generation == live.generation) &&
                prior.ref.value.isNotBlank() && digestPattern.matches(prior.digest) && scope.expiresAt?.let { it <= now } != true
        }
        val old = events.singleOrNull { it.request.ref == prior.ref && it.request.revision == prior.revision }
            ?.takeIf { it.request == prior && bound(it) } ?: return null
        val candidate = events.singleOrNull { item ->
            val next = item.request
            next.ref == prior.ref && next.revision > prior.revision &&
                (prior.replacementRevision == null || prior.replacementRevision == next.revision) &&
                next.tabRef == prior.tabRef && next.profile == prior.profile && next.task == prior.task &&
                next.effect == prior.effect && next.digest != prior.digest &&
                presentation(next, live, null, false, now) == DecisionPresentation.WAITING
        } ?: return null
        if (!bound(candidate) || candidate.scope.sequence == old.scope.sequence) return null
        return candidate.request.takeUnless { next ->
            live.events.filterIsInstance<DriveTaskEvent.Receipt>().any { it.ref == next.ref && it.revision == next.revision }
        }
    }

    fun presentation(request: DecisionRequest, snapshot: DriveTaskSnapshot?, receipt: DriveTaskEvent.Receipt?,
                     pressed: Boolean, now: Instant): DecisionPresentation {
        if (request.transient && (snapshot == null || request.sessionRef != snapshot.sessionRef ||
            snapshot.liveTabs.singleOrNull { it.ref == request.tabRef }?.profile != TabProfileKind.PRIVATE))
            return DecisionPresentation.CHANGED
        when (request.state) {
            DecisionState.REPLACED -> return DecisionPresentation.REPLACED
            DecisionState.CANCELLED -> return DecisionPresentation.CANCELLED
            DecisionState.CHANGED -> return DecisionPresentation.CHANGED
            DecisionState.EXPIRED -> return DecisionPresentation.EXPIRED
            DecisionState.DENIED -> return DecisionPresentation.DENIED
            else -> Unit
        }
        if (receipt != null && receiptMatches(request, receipt)) return when (receipt.state) {
            ReceiptState.CONFIRMED -> DecisionPresentation.CONFIRMED
            ReceiptState.FAILED -> DecisionPresentation.FAILED
            ReceiptState.UNCERTAIN -> DecisionPresentation.UNCERTAIN
        }
        if (request.state == DecisionState.UNCERTAIN) return DecisionPresentation.UNCERTAIN
        if (request.state != DecisionState.WAITING) return DecisionPresentation.AWAITING_RECEIPT
        if (now >= request.endsAt) return DecisionPresentation.EXPIRED
        if (snapshot == null || !matches(request, snapshot, now)) return DecisionPresentation.CHANGED
        if (!current(request, snapshot)) {
            if (snapshot.events.filterIsInstance<DriveTaskEvent.Decision>()
                    .any { it.request.ref == request.ref && it.request.revision > request.revision })
                return DecisionPresentation.REPLACED
            return DecisionPresentation.CHANGED
        }
        // Pressing is a local latch, not evidence that the host accepted the request.
        return if (pressed) DecisionPresentation.AWAITING_RECEIPT else DecisionPresentation.WAITING
    }
}

/** UI-side one-shot latch. The device host must independently validate revision and digest. */
class DecisionPresses {
    private data class Key(val task: DriveTaskRef, val ref: DecisionRef, val revision: Int)
    private val pressed = mutableSetOf<Key>()
    private fun key(request: DecisionRequest) = Key(request.task, request.ref, request.revision)

    fun pressed(request: DecisionRequest): Boolean = key(request) in pressed

    fun claim(request: DecisionRequest, snapshot: DriveTaskSnapshot?, now: Instant): Boolean {
        val receipts = snapshot?.events?.filterIsInstance<DriveTaskEvent.Receipt>()
            ?.filter { it.ref == request.ref && it.revision == request.revision }.orEmpty()
        if (receipts.isNotEmpty() || DecisionBinding.presentation(request, snapshot, null, pressed(request), now)
            != DecisionPresentation.WAITING) return false
        return pressed.add(key(request))
    }

    fun retain(requests: List<DecisionRequest>) {
        pressed.retainAll(requests.map(::key).toSet())
    }

    fun clear() { pressed.clear() }
}
