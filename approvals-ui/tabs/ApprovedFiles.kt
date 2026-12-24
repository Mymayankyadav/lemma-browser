// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.tabs.DriveTabBinding
import org.lemma.browser.rules.Origin
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture

/** Values supplied by the enrolled phone for one immutable upload proposal. */
data class ApprovedFileProposal(
    val taskRef: String,
    val sessionRef: String,
    val generation: Long,
    val requestRef: String,
    val revision: Int,
    val digest: String,
    val tab: DriveTabBinding,
    val origin: String,
    val frame: String,
    val field: String,
    val recipient: String,
    val fileRef: String,
    val fileVersion: Int,
    val sha256: String,
    val name: String,
    val size: Long,
    val mimeType: String,
    val expiresAtMillis: Long,
) {
    override fun toString() = "ApprovedFileProposal(redacted)"

    internal fun valid(): Boolean {
        val hash = Regex("[a-f0-9]{64}")
        return generation > 0 && revision > 0 && fileVersion > 0 && tab.tabVersion > 0 &&
            listOf(taskRef, sessionRef, requestRef, tab.tabRef, field, recipient, fileRef).all { part ->
                part.isNotBlank() && part.length <= 128 && part.none { it.isISOControl() }
            } && hash.matches(digest) && hash.matches(sha256) && Origin.parse(origin) != null &&
            (frame == "top" || Origin.parse(frame) != null) &&
            name.isNotBlank() && name.codePointCount(0, name.length) <= 120 && name !in listOf(".", "..") &&
            name.none { it.isISOControl() || it == '/' || it == '\\' || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' } &&
            size in 0..20L * 1024 * 1024 && mimeType.matches(Regex("[a-z0-9.+_-]{1,64}/[a-z0-9.+_-]{1,96}"))
    }
}

data class ApprovedFileClaim(val claimRef: String, val proposal: ApprovedFileProposal) {
    override fun toString() = "ApprovedFileClaim(redacted)"
}

/** Installed once by the native host. Return null on expiry, revocation, loss of enrollment or grant.
 * Pending classifications cannot provide the execution claim. Neither callback receives file bytes. */
interface ApprovedFileAuthority {
    fun pending(requestRef: String): ApprovedFileProposal?
    fun current(claimRef: String): ApprovedFileClaim?
}

class ApprovedFilePolicy internal constructor(
    val requestRef: String, val revision: Int, val digest: String,
    val fieldKind: String, val origin: String, val frame: String, val formActionOrigin: String?,
    val policyFacts: List<String>,
)

enum class ApprovedFileStatus { CONFIRMED, FAILED, UNCERTAIN }

class ApprovedFileResult internal constructor(
    val status: ApprovedFileStatus,
    val policy: ApprovedFilePolicy? = null,
    val acknowledgement: String? = null,
)

/** The opaque ticket belongs to one renderer document and one mapped node. */
internal class FileTarget(val ref: ElementRef, val ticket: String, val anchor: String, val policy: ApprovedFilePolicy)
internal class FileObservation(val count: Int, val name: String, val size: Long, val acknowledgement: String?)

internal interface ApprovedFilePort {
    /** The upload rule as it stands now, for the page, the frame and the form action. A claim never lifts a block. */
    fun allowsUpload(origins: List<String>): Boolean
    fun inspect(proposal: ApprovedFileProposal, live: () -> Boolean, witness: String?): CompletableFuture<FileTarget?>
    /** False means an authenticated refusal before the setter. Loss of proof is exceptional. */
    fun assign(target: FileTarget, bytes: ByteArray, live: () -> Boolean, dispatch: (() -> Boolean) -> Boolean): CompletableFuture<Boolean>
    fun observe(target: FileTarget, live: () -> Boolean): CompletableFuture<FileObservation?>
    fun retire()
}

/** UI-thread, one open operation per seat. A possible effect permanently consumes the request revision. */
internal class ApprovedFiles(
    private val scheduler: DriveScheduler,
    private val device: ApprovedFileAuthority,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private data class Revision(val task: String, val generation: Long, val request: String, val revision: Int)
    // The signed metadata can include a private filename. Keep only a digest of the entire immutable tuple.
    private class Reviewed(val seal: String, val tab: String, val anchor: String, val expires: Long) {
        var witness: String? = null
        var claimedSeal: String? = null
        var timer: AutoCloseable? = null
    }
    private val reviewed = linkedMapOf<Revision, Reviewed>()
    private var workingTab: String? = null
    private val spent = mutableSetOf<Revision>()
    private val claims = mutableSetOf<String>()
    private var withdraw: (() -> Unit)? = null
    val busy get() = withdraw != null
    var assignmentPending = false
        private set
    fun interrupt() { withdraw?.invoke() }
    fun clear(tab: String? = null) {
        if (tab == null || workingTab == tab) interrupt()
        reviewed.filterValues { tab == null || it.tab == tab }.keys.forEach(::forget)
    }
    fun close() = clear()

    private fun forget(key: Revision) { reviewed.remove(key)?.timer?.close() }

    private fun remember(key: Revision, proof: Reviewed) {
        if (reviewed.size >= 32) forget(reviewed.keys.first())
        reviewed[key] = proof
        proof.timer = scheduler.after((proof.expires - now()).coerceIn(0, 86_400_000L)) {
            if (reviewed[key] === proof) forget(key)
        }
    }

    private fun ApprovedFileProposal.seal(claim: String = ""): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (part in listOf(taskRef, sessionRef, generation, requestRef, revision, this.digest, tab.tabRef,
            tab.tabVersion, tab.profile.name, origin, frame, field, recipient, fileRef, fileVersion, sha256,
            name, size, mimeType, expiresAtMillis, claim)) {
            val encoded = part.toString().toByteArray(Charsets.UTF_16BE)
            digest.update(encoded.size.toString().toByteArray())
            digest.update(0.toByte())
            digest.update(encoded)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun ApprovedFileProposal.key() = Revision(taskRef, generation, requestRef, revision)
    fun consumed(claim: ApprovedFileClaim) = claim.claimRef in claims || claim.proposal.key() in spent

    fun classify(proposal: ApprovedFileProposal, port: ApprovedFilePort): CompletableFuture<ApprovedFilePolicy?> =
        execute(proposal, null, null, port).thenApply { it.policy }

    fun assign(claim: ApprovedFileClaim, bytes: ByteArray, port: ApprovedFilePort): CompletableFuture<ApprovedFileResult> {
        val copy = try { if (bytes.size.toLong() == claim.proposal.size && claim.proposal.valid()) bytes.copyOf() else null }
        finally { bytes.fill(0) }
        return execute(claim.proposal, claim, copy, port)
    }

    /** A fresh read of an existing selection. No file data or permission to repeat the effect. */
    fun reconcile(claim: ApprovedFileClaim, port: ApprovedFilePort): CompletableFuture<ApprovedFileResult> =
        execute(claim.proposal, claim, null, port, reconcile = true)

    private fun execute(
        proposal: ApprovedFileProposal, claim: ApprovedFileClaim?, bytes: ByteArray?, port: ApprovedFilePort,
        reconcile: Boolean = false,
    ): CompletableFuture<ApprovedFileResult> {
        val revision = proposal.key()
        if (!reconcile && claim != null && consumed(claim)) {
            bytes?.fill(0)
            return CompletableFuture.completedFuture(ApprovedFileResult(ApprovedFileStatus.UNCERTAIN))
        }
        val refused = if (reconcile) ApprovedFileStatus.UNCERTAIN else ApprovedFileStatus.FAILED
        val prior = reviewed[revision]
        if (busy || !proposal.valid() || now() >= proposal.expiresAtMillis ||
            prior != null && prior.seal != proposal.seal() ||
            claim != null && (claim.claimRef.isBlank() || claim.claimRef.length > 128 || prior == null) ||
            if (reconcile) {
                claim == null || prior?.witness == null || !consumed(claim) || prior.claimedSeal != proposal.seal(claim.claimRef)
            } else {
                revision in spent || claim != null && (bytes == null ||
                    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) } != proposal.sha256)
            }
        ) {
            bytes?.fill(0)
            return CompletableFuture.completedFuture(ApprovedFileResult(refused))
        }
        val result = CompletableFuture<ApprovedFileResult>()
        var finished = false
        var sent = false
        var policy: ApprovedFilePolicy? = null
        var deadline: AutoCloseable? = null
        var recipients = listOfNotNull(proposal.origin, proposal.frame.takeUnless { it == "top" })
        // Once the bytes are in the field, and in a reconcile, the only work left is a read.
        fun permitted() = sent || reconcile || runCatching { port.allowsUpload(recipients) }.getOrDefault(false)
        fun live() = !finished && !result.isDone && now() < proposal.expiresAtMillis && runCatching {
            if (claim == null) device.pending(proposal.requestRef) == proposal else device.current(claim.claimRef) == claim
        }.getOrDefault(false) && permitted() && now() < proposal.expiresAtMillis && !finished && !result.isDone
        fun finish(
            status: ApprovedFileStatus = if (sent) ApprovedFileStatus.UNCERTAIN else refused,
            acknowledgement: String? = null,
        ) {
            if (finished) return
            finished = true
            assignmentPending = false
            bytes?.fill(0)
            deadline?.close()
            runCatching { port.retire() }
            workingTab = null
            withdraw = null
            result.complete(ApprovedFileResult(status, policy, acknowledgement))
        }
        fun <T> await(work: () -> CompletableFuture<T>, next: (T) -> Unit) {
            try {
                work().whenComplete { value, error -> scheduler.dispatch {
                    if (!finished) try {
                        if (error != null) finish() else next(value)
                    } catch (_: RuntimeException) { finish() }
                } }
            } catch (_: RuntimeException) { finish() }
        }
        fun observe(target: FileTarget) {
            await({ port.observe(target, ::live) }) { proof ->
                if (proof != null && live() && proof.count == 1 && proof.name == proposal.name && proof.size == proposal.size)
                    finish(ApprovedFileStatus.CONFIRMED, proof.acknowledgement)
                else finish()
            }
        }
        workingTab = proposal.tab.tabRef
        assignmentPending = !reconcile && claim != null
        withdraw = { finish() }
        result.whenComplete { _, _ -> scheduler.dispatch { if (!finished) finish() } }
        deadline = scheduler.after(30_000) { finish() }
        if (!live()) finish()
        else await({ port.inspect(proposal, ::live, if (reconcile) prior?.witness else null) }) inspect@{ target ->
            if (target == null || !live()) return@inspect finish()
            val evidence = target.policy
            if (evidence.requestRef != proposal.requestRef || evidence.revision != proposal.revision ||
                evidence.digest != proposal.digest || evidence.origin != proposal.origin || evidence.frame != proposal.frame ||
                evidence.fieldKind != "file") return@inspect finish()
            if (target.anchor.isBlank() || prior != null && prior.anchor != target.anchor) return@inspect finish()
            // A classification still reports its facts. Only an operation without any can go on to a form action.
            if (evidence.policyFacts.isEmpty()) {
                recipients = recipients + listOfNotNull(evidence.formActionOrigin)
                if (!live()) return@inspect finish()
            }
            policy = evidence
            if (claim == null && evidence.policyFacts.isEmpty() && prior == null) {
                remember(revision, Reviewed(proposal.seal(), proposal.tab.tabRef, target.anchor, proposal.expiresAtMillis))
            }
            if (claim == null || evidence.policyFacts.isNotEmpty() || prior == null || reviewed[revision] !== prior)
                return@inspect finish()
            if (reconcile) return@inspect observe(target)
            val claimedSeal = proposal.seal(claim.claimRef)
            await({ port.assign(target, checkNotNull(bytes), ::live) { current ->
                // Recheck the seat *after* the host callback in live(). Neither may reenter and revoke this claim.
                if (sent || !live() || !current() || finished || result.isDone || now() >= proposal.expiresAtMillis ||
                    reviewed[revision] !== prior || revision in spent || claim.claimRef in claims) false
                else {
                    spent += revision
                    claims += claim.claimRef
                    prior.claimedSeal = claimedSeal
                    prior.witness = target.ticket
                    assignmentPending = false
                    sent = true
                    true
                }
            } }) assign@{ assigned ->
                bytes?.fill(0)
                if (!assigned) {
                    if (sent) forget(revision)
                    return@assign finish(ApprovedFileStatus.FAILED)
                }
                if (!sent || !live()) return@assign finish()
                observe(target)
            }
        }
        return result
    }
}
