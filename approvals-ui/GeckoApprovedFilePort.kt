// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.agent.DriveGuard
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.PageRead
import org.lemma.browser.agent.PageScope
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepTarget
import org.lemma.browser.agent.TargetRect
import org.lemma.browser.agent.classify.ClassifiedAction
import org.lemma.browser.agent.classify.DriveClassifier
import org.lemma.browser.agent.classify.GuardedPageReader
import org.lemma.browser.agent.classify.ProviderOrigins
import org.lemma.browser.agent.classify.ReviewPageCheck
import org.lemma.browser.agent.httpsDriveOrigin
import org.lemma.browser.agent.payment.DrivePaymentBoundary
import java.net.URI
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

/** One native claim, one document and a private renderer ticket. No command step carries bytes. */
internal class GeckoApprovedFilePort(
    private val browser: GeckoDriveBrowser,
    private val binding: GeckoDriveBrowser.ReadBinding,
    private val guard: DriveGuard,
    private val scheduler: DriveScheduler,
    private val payment: DrivePaymentBoundary?,
    private val uploadRule: (List<String>) -> Boolean,
    private val current: () -> Boolean,
) : ApprovedFilePort {
    private val ui = Executor { scheduler.dispatch(it::run) }
    private val ticket = UUID.randomUUID().toString()
    private val classifier = DriveClassifier()
    private val reader = GuardedPageReader(browser, guard, scheduler)
    private var lease: GuardLease? = null
    private var pending: CompletableFuture<*>? = null
    private var retired = false
    private var requested = false
    private var field: StepTarget? = null

    override fun allowsUpload(origins: List<String>) = uploadRule(origins)

    private fun authorized(live: () -> Boolean) = !retired && live() && current() && browser.readBinding() == binding && !retired

    private fun options() = JSONObject().put("ticket", ticket)

    private fun <T> checkedRead(live: () -> Boolean, read: () -> CompletableFuture<T>): CompletableFuture<T> {
        val boundary = payment ?: return read()
        return boundary.beginRead().thenComposeAsync({ before ->
            check(before != null && authorized(live))
            read().thenComposeAsync({ result ->
                before.verify().thenApplyAsync({ after ->
                    check(after && authorized(live))
                    result
                }, ui)
            }, ui)
        }, ui)
    }

    private fun <T> guarded(
        live: () -> Boolean, context: StepContext = binding.context, work: () -> CompletableFuture<T>,
    ): CompletableFuture<T> {
        check(authorized(live))
        return guard.arm(context).thenComposeAsync({ armed ->
            if (armed == null || !authorized(live)) {
                armed?.cancel()
                error("Assignment guard unavailable")
            }
            lease = armed
            work().thenComposeAsync({ observed ->
                check(authorized(live))
                armed.finish().thenApplyAsync({ allowed ->
                    check(allowed && authorized(live))
                    lease = null
                    observed
                }, ui)
            }, ui)
        }, ui).toCompletableFuture()
    }

    override fun inspect(proposal: ApprovedFileProposal, live: () -> Boolean, witness: String?): CompletableFuture<FileTarget?> {
        check(authorized(live))
        return checkedRead(live) { inspectField(proposal, live, witness) }
    }

    private fun inspectField(proposal: ApprovedFileProposal, live: () -> Boolean, witness: String?): CompletableFuture<FileTarget?> {
        // Screen the complete, live, guarded map. The mapper intentionally hides the name of a file field.
        val read = reader.read(binding, PageRead(PageScope.PAGE), { authorized(live) })
        pending = read
        return read.thenComposeAsync({ snapshot ->
            val page = snapshot.page.data
            check(authorized(live))
            val review = ReviewPageCheck(classifier).examine(page)
            val refs = JSONArray()
            val entries = page.getJSONArray("elements")
            for (index in 0 until entries.length()) {
                val item = entries.getJSONObject(index)
                if (item.optString("type") == "file" && item.optString("frame", "top") == proposal.frame)
                    refs.put(item.getString("ref"))
            }
            check(refs.length() > 0)
            val id = page.getString("id")
            val options = options().put("snapshot", id).put("refs", refs)
                .put("origin", proposal.origin).put("frame", proposal.frame).put("field", proposal.field)
                .put("recipient", proposal.recipient).put("name", proposal.name).put("size", proposal.size)
                .put("mimeType", proposal.mimeType).put("sha256", proposal.sha256)
                .put("expires", proposal.expiresAtMillis).put("witness", witness)
            guarded(live) {
                requested = true
                browser.approvedFile(binding, "probe", options).thenApply { data ->
                    check(data.getString("ticket") == ticket && data.getString("type") == "file" &&
                        data.getString("field") == proposal.field && data.getString("frame") == proposal.frame &&
                        data.getString("origin") == proposal.origin)
                    val ref = ElementRef(id, data.getString("ref"))
                    check((0 until refs.length()).any { refs.getString(it) == ref.ref })
                    val action = (data.opt("action") as? String)?.let(::URI)
                    val destination = action?.let { checkNotNull(it.httpsDriveOrigin()).value }
                    val frame = proposal.frame.takeUnless { it == "top" }
                    val rect = data.getJSONArray("rect")
                    check(rect.length() == 4)
                    val bounds = TargetRect(rect.getDouble(0).toFloat(), rect.getDouble(1).toFloat(),
                        rect.getDouble(2).toFloat(), rect.getDouble(3).toFloat())
                    check(bounds.left < bounds.right && bounds.top < bounds.bottom &&
                        listOf(bounds.left, bounds.top, bounds.right, bounds.bottom).all(Float::isFinite))
                    val target = StepTarget(ref, "textbox", "", "file", true, action, null,
                        emptyList(), true, bounds, frameOrigin = frame)
                    field = target
                    // Classify this exact control without ever submitting the synthetic click to a runner.
                    val kind = classifier.classify(binding.context.copy(step = DriveStep.Click(ref), target = target))
                    val protected = listOfNotNull(proposal.origin, frame, destination).firstNotNullOfOrNull(ProviderOrigins::kind)
                    val actionRisk = action?.let { classifier.review(it, emptyList()) }
                    val risk = when {
                        protected == ProviderOrigins.Kind.PAYMENT -> "payment"
                        protected == ProviderOrigins.Kind.HUMAN_CHECK -> "human_check"
                        protected == ProviderOrigins.Kind.SIGN_IN -> "unsupported_sign_in"
                        review != null -> riskFact(review.action)
                        actionRisk != null -> riskFact(actionRisk)
                        kind != ClassifiedAction.UPLOAD -> "unverifiable_effect"
                        destination != null && destination != (frame ?: proposal.origin) -> "prohibited_destination"
                        else -> null
                    }
                    FileTarget(ref, ticket, data.getString("anchor"), ApprovedFilePolicy(proposal.requestRef, proposal.revision, proposal.digest,
                        target.type, proposal.origin, proposal.frame, destination, listOfNotNull(risk)))
                }
            }
        }, ui)
    }

    private fun riskFact(action: ClassifiedAction) = when (action) {
        ClassifiedAction.PAYMENT -> "payment"
        ClassifiedAction.ORDER -> "order"
        ClassifiedAction.HUMAN_CHECK -> "human_check"
        ClassifiedAction.SIGN_IN -> "unsupported_sign_in"
        else -> "unverifiable_effect"
    }

    /** The guard is armed for the file field that the upload rule allowed, not for a read of its page. */
    override fun assign(
        target: FileTarget, bytes: ByteArray, live: () -> Boolean, dispatch: (() -> Boolean) -> Boolean,
    ): CompletableFuture<Boolean> = guarded(live, binding.context.copy(target = checkNotNull(field))) {
        check(target.ticket == ticket)
        // Keep each native message small. Chunks are inert until the one separately authorized commit.
        val chunkSize = 192 * 1024
        var copied = CompletableFuture.completedFuture(Unit)
        for (offset in 0 until maxOf(1, bytes.size) step chunkSize) {
            copied = copied.thenComposeAsync({
                check(authorized(live))
                val encoded = Base64.encodeToString(bytes, offset, minOf(chunkSize, bytes.size - offset), Base64.NO_WRAP)
                browser.approvedFile(binding, "chunk", options().put("offset", offset).put("bytes", encoded))
                    .thenApply { reply -> check(reply.optString("ticket") == ticket && reply.opt("accepted") == true) }
            }, ui)
        }
        copied.thenComposeAsync({ payment?.inspect() ?: CompletableFuture.completedFuture(true) }, ui).thenComposeAsync({ allowed ->
            check(allowed && authorized(live))
            browser.approvedFile(binding, "commit", options()) {
                dispatch { !retired && current() && browser.readBinding() == binding && !retired }
            }.thenApply { reply ->
                check(reply.getString("ticket") == ticket)
                when (reply.opt("assigned")) {
                    true -> true
                    false -> false
                    else -> error("Unknown assignment result")
                }
            }
        }, ui)
    }

    override fun observe(target: FileTarget, live: () -> Boolean): CompletableFuture<FileObservation?> {
        check(authorized(live) && target.ticket == ticket)
        return checkedRead(live) { observeField(target, live) }
    }

    private fun observeField(target: FileTarget, live: () -> Boolean): CompletableFuture<FileObservation?> {
        // A successful setter is not a receipt. Require an independently guarded, fresh field observation.
        val read = reader.read(binding, PageRead(PageScope.PAGE), { authorized(live) })
        pending = read
        return read.thenComposeAsync({ fresh ->
            check(authorized(live))
            val data = fresh.page.data
            val snapshot = data.getString("id")
            check(snapshot != target.ref.snapshotId && ReviewPageCheck(classifier).examine(data) == null)
            guarded(live) {
                browser.approvedFile(binding, "verify", options().put("snapshot", snapshot)).thenApply { reply ->
                    check(reply.getString("ticket") == ticket)
                    FileObservation(reply.getInt("count"), reply.getString("name"), reply.getLong("size"),
                        (reply.opt("acknowledgement") as? String)?.takeIf { it.length <= 160 && it.none(Char::isISOControl) })
                }
            }
        }, ui)
    }

    override fun retire() {
        retired = true
        pending?.cancel(false)
        runCatching { lease?.cancel() }
        if (requested) runCatching { browser.approvedFile(binding, "retire", options()) }
    }
}
