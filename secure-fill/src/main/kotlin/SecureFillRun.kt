// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.securefill

import org.lemma.browser.agent.DriveGuard
import org.lemma.browser.agent.DriveRulePolicy
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.SecureFillEvidence
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.rules.RuleRequest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

/** Runs on the Drive scheduler. Only this operation and the native editor can access code digits. */
internal class SecureFillRun(
    private val host: SecureFill,
    private val evaluateRule: (ByteArray) -> DriveRulePolicy.SecureRule?,
    private val prepared: PreparedSecureFill,
    private val guard: DriveGuard,
    private val scheduler: DriveScheduler,
    private val available: () -> Boolean,
    private val onResult: (StepOutcome, SecureFillEvidence?) -> Unit,
) {
    private val step = prepared.context.step as DriveStep.SecureFill
    private val nonce = UUID.randomUUID().toString()
    private val finished = CompletableFuture<Unit>()
    private val finishSignal = finished.thenApply { it }
    private var code: ReceivedCode? = null
    private var lease: GuardLease? = null
    private var timer: AutoCloseable? = null
    private var evidence: SecureFillEvidence? = null
    private var terminalOutcome: StepOutcome? = null
    private var pageEffectPossible = false
    private var deliveryPossible = false
    private var codeDeadline = Long.MAX_VALUE
    private var approvalDeadline = Long.MAX_VALUE
    private var approvalExpiresAt = Long.MAX_VALUE
    private var waitingForHost = false

    fun ownsPromptFocus(): Boolean = waitingForHost && runCatching(host.trustedPromptHasFocus).getOrDefault(false)

    fun start() = checked {
        val rule = evaluateRule(summary()) ?: return@checked end(StepOutcome.YOUR_TURN)
        deadline(120_000)
        current {
            if (step.secret == FillKind.PASSWORD) show(rule.request)
            else {
                waitingForHost = true
                host.codeSource.request(rule.request.origin, finishSignal).whenComplete { received, error ->
                    scheduler.dispatch {
                        if (terminalOutcome != null || error != null) received?.digits?.wipe()
                        if (terminalOutcome != null) return@dispatch
                        waitingForHost = false
                        checked {
                            if (received == null || error != null) end(StepOutcome.YOUR_TURN)
                            else {
                                code = received
                                checkCode(received, rule.request)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun checkCode(received: ReceivedCode, request: RuleRequest) {
        val now = host.now()
        val expires = received.arrivedAtMillis + SecureFill.CODE_LIFETIME_MS
        if (received.origin != request.origin || !received.digits.valid() ||
            prepared.boxes > 1 && received.digits.size != prepared.boxes ||
            received.sender.length !in 1..80 || received.sender.any { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() } ||
            received.digits.occursIn(received.sender) || received.arrivedAtMillis !in 0..now
        ) return end(StepOutcome.YOUR_TURN)
        if (now >= expires) return end(StepOutcome.EXPIRED)
        if (host.wasUsed(received)) return end(StepOutcome.YOUR_TURN)
        codeDeadline = scheduler.nowMillis() + expires - now
        deadline(minOf(120_000, expires - now))
        awaitForeground(scheduler.nowMillis() + 3_000) { show(request) }
    }

    private fun show(request: RuleRequest) {
        if (!ruleStillMatches(request, summary())) return end(StepOutcome.YOUR_TURN)
        waitingForHost = true
        val received = code
        val sheet = FillSheetRequest(request.origin, step.secret, received?.sender,
            received?.let { it.arrivedAtMillis + SecureFill.CODE_LIFETIME_MS }, received?.let { "••••" })
        host.sheet.show(sheet, finishSignal).receive { choice ->
            waitingForHost = false
            when (choice) {
                FillChoice.APPROVE -> sign(request)
                FillChoice.DECLINE -> end(StepOutcome.DECLINED)
                FillChoice.YOUR_TURN, null -> end(StepOutcome.YOUR_TURN)
            }
        }
    }

    private fun sign(request: RuleRequest) {
        if (expired()) return end(StepOutcome.EXPIRED)
        approvalExpiresAt = host.now() + SecureFill.APPROVAL_LIFETIME_MS
        approvalDeadline = scheduler.nowMillis() + SecureFill.APPROVAL_LIFETIME_MS
        deadline(minOf(approvalDeadline, codeDeadline) - scheduler.nowMillis())
        val frame = summary(request)
        if (!ruleStillMatches(request, frame)) return end(StepOutcome.YOUR_TURN)
        waitingForHost = true
        host.signer.sign(frame.copyOf(), finishSignal).receive { signature ->
            waitingForHost = false
            if (signature == null) return@receive end(StepOutcome.DECLINED)
            if (expired()) return@receive end(StepOutcome.EXPIRED)
            val finalRule = evaluateRule(frame)
            if (finalRule?.request != request || signature.size !in 1..512 ||
                !host.verifier.verifies(request.ownerId, request.phoneId, frame.copyOf(), signature.copyOf())
            ) return@receive end(StepOutcome.DECLINED)
            evidence = SecureFillEvidence(finalRule.requirement.stepSummaryDigest, Base64.getEncoder().encodeToString(signature))
            // Host UI can complete just before the activity regains window focus.
            awaitForeground(scheduler.nowMillis() + 3_000) { dispatch(request, frame) }
        }
    }

    private fun awaitForeground(until: Long, ready: () -> Unit) {
        if (terminalOutcome != null) return
        if (expired()) return end(StepOutcome.EXPIRED)
        if (available()) current(ready)
        else if (scheduler.nowMillis() >= until) end(StepOutcome.YOUR_TURN)
        else scheduler.after(25) { checked { awaitForeground(until, ready) } }
    }

    private fun dispatch(request: RuleRequest, frame: ByteArray) {
        fun allowed(): Boolean {
            if (terminalOutcome != null || !available() || expired() || !ruleStillMatches(request, frame)) return false
            // The host's policy callback can interrupt Drive on this same scheduler.
            return terminalOutcome == null
        }
        if (!allowed()) return denied()
        guard.arm(prepared.context).whenComplete { armed, failure ->
            scheduler.dispatch {
                if (terminalOutcome != null) {
                    runCatching { armed?.cancel() }
                    return@dispatch
                }
                checked {
                    lease = armed
                    if (failure != null || armed == null || !allowed()) denied()
                    else current {
                        if (!allowed()) return@current denied()
                        val received = code
                        fun remaining(): Long {
                            if (!allowed()) return 0
                            val budget = inputBudget()
                            return if (terminalOutcome == null) budget else 0
                        }
                        val input = SecureInput(
                            remainingMillis = ::remaining,
                            beginDelivery = {
                                remaining().also { budget ->
                                    if (budget > 0) deliveryPossible = true
                                }
                            },
                            beginPageEffect = {
                                (remaining() > 0).also { allowed ->
                                    if (allowed) pageEffectPossible = true
                                }
                            },
                        )
                        val fill = if (step.secret == FillKind.CODE) {
                            if (received == null || !host.claim(received)) return@current denied()
                            prepared.typeCode(received.digits, input)
                        } else {
                            waitingForHost = true
                            prepared.fillPassword({ virtualId, stillAuthorized ->
                                val target = PasswordTarget(request.origin, step.target, prepared.context.tabId, virtualId)
                                host.passwordFill.fill(target, stillAuthorized, finishSignal)
                            }, input, finishSignal)
                        }
                        fill.receive { filled ->
                            if (filled == true && deliveryPossible && allowed()) {
                                end(StepOutcome.FILLED)
                            } else denied()
                        }
                    }
                }
            }
        }
    }

    private fun current(next: () -> Unit) {
        prepared.isCurrent().receive { unchanged ->
            if (unchanged != true) denied() else next()
        }
    }

    private fun expired(): Boolean {
        val now = scheduler.nowMillis()
        val wall = host.now()
        return now >= codeDeadline || now >= approvalDeadline || wall >= approvalExpiresAt ||
            code?.let { wall >= it.arrivedAtMillis + SecureFill.CODE_LIFETIME_MS } == true
    }

    private fun inputBudget(): Long {
        val elapsed = scheduler.nowMillis()
        val wall = host.now()
        return minOf(codeDeadline - elapsed, approvalDeadline - elapsed, approvalExpiresAt - wall,
            code?.let { it.arrivedAtMillis + SecureFill.CODE_LIFETIME_MS - wall } ?: Long.MAX_VALUE).coerceAtLeast(0)
    }

    private fun ruleStillMatches(request: RuleRequest, frame: ByteArray) =
        evaluateRule(frame)?.request == request

    private fun deadline(delay: Long) {
        timer?.close()
        timer = scheduler.after(delay.coerceAtLeast(0)) { end(StepOutcome.EXPIRED) }
    }

    private fun denied() = end(if (expired()) StepOutcome.EXPIRED else StepOutcome.YOUR_TURN)

    fun cancel() {
        if (terminalOutcome == StepOutcome.FILLED) terminalOutcome = StepOutcome.YOUR_TURN
        else end(StepOutcome.YOUR_TURN)
    }

    private fun end(outcome: StepOutcome) {
        if (terminalOutcome != null) return
        terminalOutcome = outcome
        waitingForHost = false
        timer?.close()
        code?.digits?.wipe()
        code = null
        val armed = lease
        lease = null
        val retirement = try {
            prepared.revokeInput()
        } catch (_: RuntimeException) {
            CompletableFuture.completedFuture(false)
        }
        finished.complete(Unit)
        if (armed == null || !pageEffectPossible && !deliveryPossible) {
            runCatching { armed?.cancel() }
            onResult(checkNotNull(terminalOutcome), evidence)
            return
        }
        retirement.whenComplete { retired, failure ->
            scheduler.dispatch {
                // A proof's deadline cannot settle a command that already entered Gecko.
                if (retired == true && failure == null) checkPageEffects(armed)
            }
        }
    }

    private fun checkPageEffects(armed: GuardLease) {
        // Focus and partial edits may produce requests even when the fill is refused.
        val postCheck = try {
            armed.finish()
        } catch (_: RuntimeException) {
            CompletableFuture.completedFuture(false)
        }
        postCheck.whenComplete { safe, failure ->
            scheduler.dispatch {
                val checked = if (safe == true && failure == null) checkNotNull(terminalOutcome) else StepOutcome.FAILED
                if (checked != StepOutcome.FILLED) runCatching { armed.cancel() }
                onResult(checked, evidence)
            }
        }
    }

    private fun checked(block: () -> Unit) {
        if (terminalOutcome == null) {
            try {
                block()
            } catch (_: RuntimeException) {
                denied()
            }
        }
    }

    private fun <T> CompletionStage<T>.receive(next: (T?) -> Unit) {
        whenComplete { value, failure ->
            scheduler.dispatch { checked { next(if (failure == null) value else null) } }
        }
    }

    private fun summary(request: RuleRequest? = null): ByteArray {
        val received = code
        val values = linkedMapOf(
            "action" to step.secret.action.wireName,
            "arrivalMillis" to received?.arrivedAtMillis,
            "expiresAtMillis" to approvalExpiresAt.takeIf { request != null },
            "field" to step.target.ref,
            "kind" to step.secret.wireName,
            "origin" to request?.origin?.value,
            "sender" to received?.sender,
            "session" to request?.sessionId,
            "snapshot" to step.target.snapshotId,
            "step" to nonce,
            "tab" to prepared.context.tabId,
            "target" to prepared.targetBinding,
            "version" to 1,
        )
        return values.entries.joinToString(",", "{", "}") { (key, value) ->
            "\"$key\":" + if (value is String) quote(value) else value.toString()
        }.toByteArray(Charsets.UTF_8)
    }

    private fun quote(value: String) = buildString {
        append('"')
        for (char in value) {
            when (char) {
                '"', '\\' -> append('\\').append(char)
                in '\u0000'..'\u001f' -> append("\\u").append(char.code.toString(16).padStart(4, '0'))
                else -> append(char)
            }
        }
        append('"')
    }
}
