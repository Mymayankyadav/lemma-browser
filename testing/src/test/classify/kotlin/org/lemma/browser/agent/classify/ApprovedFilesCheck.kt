// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.agent.*
import org.lemma.browser.agent.tabs.DriveTabBinding
import org.lemma.browser.agent.tabs.DriveTabProfile
import org.lemma.browser.approvals.*
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Decision
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.lemma.browser.rules.RuleScope
import org.lemma.browser.rules.ScopedRule
import org.lemma.browser.rules.SiteGroup
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture

internal object ApprovedFilesCheck {
    private val payload = "Synthetic application".toByteArray()
    private val sha = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
    private val ref = ElementRef("11111:1", "e7")
    private val request = ApprovedFileProposal(
        "task", "session", 4, "request", 3, "c".repeat(64),
        DriveTabBinding("t2", 7L, DriveTabProfile.PRIVATE), "https://shop.test", "top",
        "transcript", "admissions", "file-001", 2, sha, "sample.pdf", payload.size.toLong(), "application/pdf", 100_000,
    )
    private val claim = ApprovedFileClaim("claim", request)

    private class Fixture : ApprovedFileAuthority, DriveScheduler, ApprovedFilePort {
        var now = 1L
        var pending: ApprovedFileProposal? = request
        var liveClaim: ApprovedFileClaim? = claim
        var field = "first-node-and-action"
        var facts = emptyList<String>()
        var effects = 0
        var probes = 0
        var releases = 0
        var deadline: (() -> Unit)? = null
        var before: () -> Unit = {}
        var seatCurrent: () -> Boolean = { true }
        var accepted = true
        var lostReply = false
        var mayUpload: (List<String>) -> Boolean = { true }
        var action: String? = request.origin
        override fun allowsUpload(origins: List<String>) = mayUpload(origins)
        var copied: ByteArray? = null
        var result = CompletableFuture<FileObservation?>()
        val files = ApprovedFiles(this, this) { now }
        override fun nowMillis() = now
        override fun dispatch(action: () -> Unit) = action()
        override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
            deadline = action
            return AutoCloseable { deadline = null }
        }
        override fun pending(requestRef: String) = pending
        override fun current(claimRef: String) = liveClaim
        override fun inspect(proposal: ApprovedFileProposal, live: () -> Boolean, witness: String?): CompletableFuture<FileTarget?> {
            probes++
            if (witness != null) check(witness == "native-only" && !files.assignmentPending && effects == 1)
            check(live())
            val policy = ApprovedFilePolicy(request.requestRef, request.revision, request.digest, "file",
                request.origin, proposal.frame, action, facts)
            return CompletableFuture.completedFuture(FileTarget(ref, "native-only", field, policy))
        }
        override fun assign(
            target: FileTarget, bytes: ByteArray, live: () -> Boolean, dispatch: (() -> Boolean) -> Boolean,
        ): CompletableFuture<Boolean> {
            copied = bytes
            check(bytes.contentEquals(payload) && live())
            check(files.assignmentPending)
            before()
            if (!dispatch(seatCurrent) || !accepted) return CompletableFuture.completedFuture(false)
            effects++
            check(!files.assignmentPending && !dispatch(seatCurrent))
            return CompletableFuture<Boolean>().also {
                if (lostReply) it.completeExceptionally(IllegalStateException()) else it.complete(true)
            }
        }
        override fun observe(target: FileTarget, live: () -> Boolean) = result
        override fun retire() { releases++ }

        fun classify() {
            val policy = checkNotNull(files.classify(request, this).join())
            check(policy.requestRef == request.requestRef && policy.revision == request.revision &&
                policy.digest == request.digest && policy.policyFacts == facts && effects == 0)
        }
        fun assign(bytes: ByteArray = payload.copyOf()): CompletableFuture<ApprovedFileResult> {
            val reply = files.assign(claim, bytes, this)
            check(bytes.all { it == 0.toByte() })
            return reply
        }
    }

    fun run(policy: ClassifiedDrivePolicy) {
        // An ordinary tool click is still denied, even on an otherwise permitted general site.
        val target = StepTarget(ref, "textbox", "", "file", true, null, null, emptyList(), true, TargetRect(1f, 1f, 4f, 4f))
        check(policy.evaluate(StepContext(DriveStep.Click(ref), "t2", URI(request.origin), target = target)) == StepPermission.Block)
        check(StepKind.entries.none { it.name.contains("UPLOAD") })
        check(DriveBrowser::class.java.methods.none { it.name == "assignApprovedFile" })
        check(FileTarget::class.java.declaredFields.none { it.type == ByteArray::class.java })

        Fixture().apply {
            check(assign().join().status == ApprovedFileStatus.FAILED && probes == 0)
            pending = null
            check(files.classify(request, this).join() == null && probes == 0)
            pending = request
            classify()
            liveClaim = null
            check(assign().join().status == ApprovedFileStatus.FAILED && effects == 0)
        }
        val changes = with(request) { listOf(
            copy(taskRef = "other"), copy(sessionRef = "other"), copy(generation = generation + 1),
            copy(requestRef = "other"), copy(revision = revision + 1), copy(digest = "b".repeat(64)),
            copy(tab = tab.copy(tabRef = "t3")), copy(tab = tab.copy(tabVersion = tab.tabVersion + 1)),
            copy(tab = tab.copy(profile = DriveTabProfile.PERSONAL)), copy(origin = "https://other.shop.test"),
            copy(frame = "https://frame.test"), copy(field = "photo"), copy(recipient = "other"),
            copy(fileRef = "file-002"), copy(fileVersion = 3), copy(sha256 = "a".repeat(64)),
            copy(name = "new.pdf"), copy(size = size + 1), copy(mimeType = "text/plain"), copy(expiresAtMillis = 2),
        ) }
        for (changed in changes) {
            Fixture().apply {
                pending = changed
                check(files.classify(request, this).join() == null && probes == 0)
                pending = request
                classify()
                liveClaim = claim.copy(proposal = changed)
                check(assign().join().status == ApprovedFileStatus.FAILED && probes == 1 && effects == 0)
                liveClaim = claim
                before = { liveClaim = claim.copy(proposal = changed) }
                check(assign().join().status == ApprovedFileStatus.FAILED && effects == 0)
                check(checkNotNull(copied).all { it == 0.toByte() })
            }
        }
        Fixture().apply {
            classify()
            liveClaim = claim.copy(claimRef = "other")
            check(assign().join().status == ApprovedFileStatus.FAILED)
            liveClaim = claim
            check(assign(ByteArray(payload.size)).join().status == ApprovedFileStatus.FAILED)
            check(assign(payload.copyOf(payload.size - 1)).join().status == ApprovedFileStatus.FAILED)
            check(effects == 0 && probes == 1)
            field = "replacement"
            check(assign().join().status == ApprovedFileStatus.FAILED && effects == 0)
            check(files.classify(request, this).join() == null)
        }
        for (reason in listOf("payment", "human_check", "unsupported_sign_in", "prohibited_destination")) {
            Fixture().apply {
                facts = listOf(reason)
                classify()
                check(assign().join().status == ApprovedFileStatus.FAILED && effects == 0)
            }
        }
        Fixture().apply {
            classify()
            before = { now = request.expiresAtMillis }
            check(assign().join().status == ApprovedFileStatus.FAILED && effects == 0)
        }
        Fixture().apply {
            classify()
            before = { files.interrupt() }
            check(assign().join().status == ApprovedFileStatus.FAILED && effects == 0)
        }
        Fixture().apply {
            classify()
            accepted = false
            check(assign().join().status == ApprovedFileStatus.FAILED && effects == 0)
        }
        Fixture().apply {
            classify()
            seatCurrent = { false }
            check(assign().join().status == ApprovedFileStatus.FAILED && effects == 0 && !files.consumed(claim))
            seatCurrent = { files.interrupt(); true }
            check(assign().join().status == ApprovedFileStatus.FAILED && effects == 0 && !files.consumed(claim))
        }
        liveUploadRule()
        val observed = FileObservation(1, request.name, request.size, "Received")
        Fixture().apply {
            classify()
            val answer = assign()
            check(effects == 1 && !answer.isDone && files.busy)
            check(checkNotNull(copied).all { it == 0.toByte() })
            result.complete(observed)
            val receipt = answer.join()
            check(receipt.status == ApprovedFileStatus.CONFIRMED && receipt.acknowledgement == "Received")
            check(receipt.policy?.digest == request.digest && !files.busy && releases == 2)
        }
        for (failure in listOf("lost", "missing", "count", "name", "size", "expired", "stop", "timeout", "navigation")) {
            Fixture().apply {
                classify()
                lostReply = failure == "lost"
                val answer = assign()
                check(effects == 1)
                when (failure) {
                    "missing" -> result.complete(null)
                    "count" -> result.complete(FileObservation(2, request.name, request.size, null))
                    "name" -> result.complete(FileObservation(1, "other", request.size, null))
                    "size" -> result.complete(FileObservation(1, request.name, 0, null))
                    "expired" -> now = request.expiresAtMillis
                    "stop" -> files.close()
                    "timeout" -> checkNotNull(deadline).invoke()
                    "navigation" -> result.completeExceptionally(IllegalStateException())
                }
                result.complete(observed)
                check(answer.join().status == ApprovedFileStatus.UNCERTAIN && answer.join().acknowledgement == null)
                check(assign().join().status == ApprovedFileStatus.UNCERTAIN && effects == 1)
                val replacement = claim.copy(claimRef = "same-request-second-claim")
                liveClaim = replacement
                check(files.assign(replacement, payload.copyOf(), this).join().status == ApprovedFileStatus.UNCERTAIN)
                check(effects == 1 && !files.busy)
            }
        }
        Fixture().apply {
            classify()
            check(files.reconcile(claim, this).join().status == ApprovedFileStatus.UNCERTAIN && probes == 1)
            lostReply = true
            check(assign().join().status == ApprovedFileStatus.UNCERTAIN && effects == 1)
            for (changed in changes) {
                val other = claim.copy(proposal = changed)
                liveClaim = other
                check(files.reconcile(other, this).join().status == ApprovedFileStatus.UNCERTAIN && probes == 2)
            }
            liveClaim = claim.copy(claimRef = "different")
            check(files.reconcile(checkNotNull(liveClaim), this).join().status == ApprovedFileStatus.UNCERTAIN)
            liveClaim = null
            check(files.reconcile(claim, this).join().status == ApprovedFileStatus.UNCERTAIN && probes == 2)
            liveClaim = claim
            val pending = files.reconcile(claim, this)
            check(files.busy && !files.assignmentPending && effects == 1 && !pending.isDone)
            result.complete(observed)
            check(pending.join().status == ApprovedFileStatus.CONFIRMED && effects == 1 && probes == 3)
            files.clear(request.tab.tabRef)
            check(files.reconcile(claim, this).join().status == ApprovedFileStatus.UNCERTAIN && probes == 3)
            check(assign().join().status == ApprovedFileStatus.UNCERTAIN && effects == 1)
        }
        println("B50 native file authority, binding changes, receipts and uncertain replay passed")
    }

    /** The Owner's rules decide an upload at every step up to the effect. A valid claim never lifts a block. */
    private fun liveUploadRule() {
        val observed = FileObservation(1, request.name, request.size, "Received")
        // Blocked before the page is touched: no probe, no facts, no effect.
        Fixture().apply {
            mayUpload = { false }
            check(files.classify(request, this).join() == null && probes == 0)
            check(assign().join().status == ApprovedFileStatus.FAILED && probes == 0 && effects == 0)
        }
        // Tightened after the classification, before the claim is used.
        Fixture().apply {
            classify()
            mayUpload = { false }
            check(assign().join().status == ApprovedFileStatus.FAILED && probes == 1 && effects == 0 && !files.consumed(claim))
        }
        // Tightened while the bytes are being copied: the one authorized commit is refused.
        Fixture().apply {
            classify()
            before = { mayUpload = { false } }
            check(assign().join().status == ApprovedFileStatus.FAILED && effects == 0 && !files.consumed(claim))
            check(checkNotNull(copied).all { it == 0.toByte() })
        }
        // A rule that cannot be read is a block.
        Fixture().apply {
            mayUpload = { error("No rule") }
            check(files.classify(request, this).join() == null && probes == 0)
        }
        // The page, the frame and the form action are each judged by their own rule.
        val framed = request.copy(frame = "https://frame.test")
        for (blocked in listOf(request.origin, framed.frame, "https://action.test")) {
            Fixture().apply {
                pending = framed
                action = "https://action.test"
                mayUpload = { origins -> blocked !in origins }
                check(files.classify(framed, this).join() == null && effects == 0) { blocked }
            }
        }
        // A field that is refused anyway still reports why, whatever the rule for its form action.
        Fixture().apply {
            action = "https://action.test"
            facts = listOf("prohibited_destination")
            mayUpload = { origins -> action !in origins }
            check(files.classify(request, this).join()?.policyFacts == facts && effects == 0)
        }
        // After the effect only a read is left. Its evidence is still collected under a new block.
        Fixture().apply {
            classify()
            val answer = assign()
            check(effects == 1)
            mayUpload = { false }
            result.complete(observed)
            check(answer.join().status == ApprovedFileStatus.CONFIRMED && effects == 1)
            check(files.reconcile(claim, this).join().status == ApprovedFileStatus.CONFIRMED && effects == 1)
        }

        val defaults = checkNotNull(RuleDefaults::class.java.getResourceAsStream("/site-rules.defaults.yaml"))
            .bufferedReader().use { RuleDefaults.parse(it.readText() +
                "  https://shop.test: general\n  https://frame.test: general\n  https://bank.test: transaction\n") }
        var decision: Decision? = null
        var preset = Preset.STANDARD
        var supplied = setOf(ActionClass.UPLOAD, ActionClass.FIELD_EDIT)
        val policy = DriveRulePolicy(RuleEngine(defaults), inputs = { origin, action ->
            val rule = RuleRequest("owner", "phone", "session", defaults.revision, origin, action, preset)
            DriveRuleInputs(rule, site = decision?.takeIf { action == ActionClass.UPLOAD }?.let {
                ScopedRule("owner", origin, action, RuleScope.SITE, null, it) })
                .takeIf { action in supplied && origin.value != "https://unknown.test" }
        }) { null }
        check(policy.allowsApprovedUpload(listOf(request.origin, "https://frame.test")))
        for (refused in listOf(emptyList(), listOf("not an origin"), listOf("https://unknown.test"),
            listOf("https://bank.test"), listOf(request.origin, "https://bank.test"))) {
            check(!policy.allowsApprovedUpload(refused)) { refused.toString() }
        }
        // Uploads and edits have the same rows in the shipped rules. The approved path relies on that.
        val rows = checkNotNull(RuleDefaults::class.java.getResourceAsStream("/site-rules.defaults.yaml"))
            .bufferedReader().use { it.readText() }
        val grouped = rows.substringAfter("\ngroups:")
        val edits = Regex("    field\\.edit: (\\S+)").findAll(grouped).map { it.groupValues[1] }.toList()
        val uploads = Regex("    upload: (\\S+)").findAll(grouped).map { it.groupValues[1] }.toList()
        check(edits.size == SiteGroup.entries.size + Preset.entries.size && edits == uploads) { "$edits $uploads" }

        // The Owner's exact claim answers an ask. It is not an answer to a block or to a screen lock.
        for ((rule, expected) in mapOf(Decision.ALLOW to true, Decision.SESSION_ONLY to true, Decision.ASK_EVERY_TIME to true,
            Decision.PASSKEY to false, Decision.BLOCKED to false)) {
            decision = rule
            check(policy.allowsApprovedUpload(listOf(request.origin)) == expected) { rule.name }
        }
        decision = null
        supplied = setOf(ActionClass.READ, ActionClass.FIELD_EDIT)
        check(!policy.allowsApprovedUpload(listOf(request.origin))) { "A host that has no upload rule cannot upload" }
        supplied = setOf(ActionClass.READ, ActionClass.UPLOAD)
        check(!policy.allowsApprovedUpload(listOf(request.origin))) { "A site that cannot be edited cannot take a file" }
        supplied = setOf(ActionClass.UPLOAD, ActionClass.FIELD_EDIT)
        preset = Preset.READ_ONLY
        check(!policy.allowsApprovedUpload(listOf(request.origin))) { "A read-only task cannot upload" }
    }
}
