// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.agent.DriveRuleInputs
import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.DriveBrowser
import org.lemma.browser.agent.DrivePolicy
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.DriveTab
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.MediaDownloadEvidence
import org.lemma.browser.agent.PreparedBrowserStep
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.StepRunner
import org.lemma.browser.agent.StepTarget
import org.lemma.browser.agent.TargetRect
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Decision
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.PhoneAuthority
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RelaxationStatement
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.lemma.browser.rules.SignedRelaxation
import java.net.URI
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.concurrent.CompletableFuture

internal object MediaDriveCheck {
    fun run() {
        val origin = checkNotNull(Origin.parse("https://lectures.fixture.invalid"))
        val neverAsk = checkNotNull(Origin.parse("https://never-ask.fixture.invalid"))
        val defaults = RuleDefaults.parse(checkNotNull(RuleDefaults::class.java.getResource("/site-rules.defaults.yaml"))
            .readText().replaceFirst("  download: blocked", "  download: allow") +
            "  ${origin.value}: general\n  ${neverAsk.value}: general\n")
        val now = 1_700_000_000L
        val phone = key()
        val lock = key()
        val authority = checkNotNull(PhoneAuthority.fromPinnedKey("owner", "phone", "rules", phone.public.encoded)
            ?.withPinnedPasskey("lock", lock.public.encoded))
        val engine = RuleEngine(defaults, authority, Clock.fixed(Instant.ofEpochSecond(now), ZoneOffset.UTC))
        val request = RuleRequest("owner", "phone", "drive", defaults.revision, origin, ActionClass.MEDIA_SAVE, Preset.STANDARD)
        val statement = RelaxationStatement("rules", request, defaults.revision, Decision.ASK_EVERY_TIME,
            Decision.ALLOW, now - 1, now + 60)
        val signed = SignedRelaxation(statement, sign(phone, statement.signingBytes()),
            sign(lock, statement.approvalSigningBytes("lock")))
        var proof: SignedRelaxation? = null
        val policy = ClassifiedDrivePolicy(DriveClassifier(), engine, { target, action ->
            if (target != origin && target != neverAsk) null else DriveRuleInputs(request.copy(origin = target, action = action),
                relaxation = proof.takeIf { action == ActionClass.MEDIA_SAVE })
        })
        val target = ElementRef("123-456-789:1", "e1")
        val direct = URI("${origin.value}/lecture.mp4")
        val context = StepContext(DriveStep.Download(target), "tab", URI("${origin.value}/course"), direct,
            StepTarget(target, "link", "Download lecture", "", false, direct, null, emptyList(),
                true, TargetRect(10f, 20f, 30f, 40f), downloadTarget = true),
            mediaDownload = MediaDownloadEvidence(true))
        check(policy.evaluate(context) == StepPermission.Block) { "Drive must refuse a licensed Ask file" }
        proof = signed.copy(passkeySignatureBase64 = null)
        check(policy.evaluate(context) == StepPermission.Block) { "Drive must refuse an unlocked relaxation" }
        proof = signed
        check(policy.evaluate(context) == StepPermission.Allow)
        check(policy.evaluate(context.copy(mediaDownload = null)) == StepPermission.Block)
        check(policy.evaluate(context.copy(mediaDownload = MediaDownloadEvidence(false))) == StepPermission.Block)
        val foreign = URI("${neverAsk.value}/lecture.mp4")
        check(engine.evaluate(request.copy(origin = neverAsk, action = ActionClass.DOWNLOAD)) == Decision.ALLOW)
        check(policy.evaluate(context.copy(destination = foreign, target = context.target?.copy(destination = foreign))) ==
            StepPermission.Block) { "An installed never-ask download destination must remain blocked for media" }
        val script = URI("${origin.value}/utils.ts")
        val ordinary = context.copy(destination = script, target = context.target?.copy(destination = script), mediaDownload = null)
        check(policy.evaluate(ordinary) == StepPermission.Allow)
        verifyTransferDeadline(context, completes = true)
        verifyTransferDeadline(context, completes = false)
        verifyTransferDeadline(ordinary, completes = true)
        verifyTransferDeadline(ordinary, completes = false)
        println("B36 Drive save requires a direct decoder proof and a locked Allow rule")
    }

    private fun verifyTransferDeadline(context: StepContext, completes: Boolean) {
        var deadline: (() -> Unit)? = null
        var progressing = true
        var cancelled = false
        lateinit var authorized: () -> Boolean
        val transfer = CompletableFuture<Boolean>()
        val events = mutableListOf<DriveAuditEvent>()
        val clock = object : DriveScheduler {
            override fun nowMillis() = 0L
            override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
                if (delayMillis == 15_000L) deadline = action
                return AutoCloseable { if (deadline === action) deadline = null }
            }
            override fun dispatch(action: () -> Unit) = action()
        }
        val browser = object : DriveBrowser {
            override fun isAvailable() = true
            override fun tabs(): List<DriveTab> = emptyList()
            override fun prepare(step: DriveStep): CompletableFuture<PreparedBrowserStep?> =
                CompletableFuture.completedFuture(object : PreparedBrowserStep {
                    override val context = context
                })
            override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletableFuture<Boolean> {
                authorized = stillAuthorized
                return transfer
            }
            override fun hasDownloadProgress() = progressing
            override fun cancelInput() { cancelled = true }
        }
        val runner = StepRunner(browser, DrivePolicy { StepPermission.Allow }, {
            CompletableFuture.completedFuture(object : GuardLease {
                override fun finish() = CompletableFuture.completedFuture(true)
                override fun cancel() = Unit
            })
        }, { events.add(it) }, clock)
        check(runner.giveBack())
        val expected = if (completes) StepOutcome.APPLIED else StepOutcome.FAILED
        val expectedAction = if (context.mediaDownload == null) context.step.action else "media.save"
        val result = runner.run(listOf(context.step)).thenApply { outcomes ->
            check(events.single().action == expectedAction)
            check(events.single().outcome == expected)
            outcomes.single().outcome
        }
        checkNotNull(deadline).invoke()
        check(!result.isDone && authorized() && !cancelled)
        if (completes) transfer.complete(true)
        else {
            progressing = false
            checkNotNull(deadline).invoke()
            check(cancelled && !authorized())
        }
        check(result.join() == expected)
    }

    private fun key() = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

    private fun sign(key: KeyPair, bytes: ByteArray): String = Signature.getInstance("SHA256withECDSA").run {
        initSign(key.private)
        update(bytes)
        Base64.getEncoder().encodeToString(sign())
    }
}
