// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.approval

import org.lemma.browser.agent.DriveKey
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.ScreenPoint
import org.lemma.browser.agent.ScreenshotRef
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepTarget
import org.lemma.browser.agent.containsCardNumber
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.PasskeyRequirement
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Only reviewable data crosses into the approval sheet. Code digits and passwords have no representation. */
sealed class ApprovalDetails(val action: ActionClass) {
    internal abstract fun json(): Map<String, Any>

    class Order(items: List<String>, val total: String, val paymentLabel: String, val deliveryLabel: String) :
        ApprovalDetails(ActionClass.ORDER) {
        val items = reviewList(items)

        init {
            reviewText(total)
            reviewText(paymentLabel)
            reviewText(deliveryLabel)
        }

        override fun json() = mapOf("deliveryLabel" to deliveryLabel, "items" to items,
            "paymentLabel" to paymentLabel, "total" to total)
    }

    class Send(to: List<String>, cc: List<String>, bcc: List<String>, val subject: String, body: String) :
        ApprovalDetails(ActionClass.SEND) {
        val to = reviewList(to, allowEmpty = true)
        val cc = reviewList(cc, allowEmpty = true)
        val bcc = reviewList(bcc, allowEmpty = true)
        val firstLines: String
        private val bodySha256: String

        init {
            require(this.to.isNotEmpty() || this.cc.isNotEmpty() || this.bcc.isNotEmpty())
            reviewText(subject, allowEmpty = true)
            reviewText(body, limit = 4096, allowEmpty = true, multiline = true)
            firstLines = body.lineSequence().take(3).joinToString("\n")
            bodySha256 = sha256(body)
        }

        override fun json() = mapOf("bcc" to bcc, "bodySha256" to bodySha256, "cc" to cc,
            "firstLines" to firstLines, "subject" to subject, "to" to to)
    }

    class AccountCreate(val account: String) : ApprovalDetails(ActionClass.ACCOUNT_CREATE) {
        init { reviewText(account) }
        override fun json() = mapOf("account" to account)
    }

    class AccountChange private constructor(val setting: String, val value: String?) :
        ApprovalDetails(ActionClass.ACCOUNT_CHANGE) {
        init {
            reviewText(setting)
            if (value != null) reviewText(value, allowEmpty = true)
        }

        override fun json(): Map<String, Any> = if (value == null) mapOf("masked" to true, "setting" to setting)
            else mapOf("masked" to false, "setting" to setting, "value" to value)

        companion object {
            fun visible(setting: String, value: String) = AccountChange(setting, value)
            fun masked(setting: String) = AccountChange(setting, null)
        }
    }

    class Delete(objects: List<String>) : ApprovalDetails(ActionClass.DELETE) {
        val objects = reviewList(objects)
        override fun json() = mapOf("objects" to objects)
    }

    class Code(val sender: String, val receivedAtMs: Long) : ApprovalDetails(ActionClass.SECRET_FILL_CODE) {
        init {
            reviewText(sender, limit = 160)
            require(receivedAtMs in 0..MAX_FRAME_TIME_MS - VALIDITY_MS)
        }
        val expiresAtMs: Long get() = receivedAtMs + VALIDITY_MS
        override fun json() = mapOf("receivedAtMs" to receivedAtMs, "sender" to sender)

        companion object { const val VALIDITY_MS = 600_000L }
    }

    data object Password : ApprovalDetails(ActionClass.SECRET_FILL_PASSWORD) {
        override fun json() = emptyMap<String, Any>()
    }
}

/** Local presentation metadata from a trusted typed step, never from page text.
 * This does not change the authenticated approval JSON or its digest.
 * Focused text is deliberately not retained.
 */
internal class B48StepSummary private constructor(
    val kind: StepKind,
    val key: DriveKey? = null,
    val screenshot: ScreenshotRef? = null,
    val point: ScreenPoint? = null,
    val end: ScreenPoint? = null,
) {
    companion object {
        fun from(step: DriveStep): B48StepSummary? = when (step) {
            is DriveStep.Key -> B48StepSummary(step.kind, key = step.key)
            is DriveStep.PointTap -> B48StepSummary(step.kind, screenshot = step.screenshot, point = step.at)
            is DriveStep.PointDrag -> B48StepSummary(step.kind, screenshot = step.screenshot, point = step.from, end = step.to)
            is DriveStep.PointScroll -> B48StepSummary(step.kind, screenshot = step.screenshot, point = step.at)
            is DriveStep.TypeFocused, is DriveStep.Wait -> B48StepSummary(step.kind)
            else -> null
        }
    }
}

internal fun StepKind.isB48Point() = this in setOf(StepKind.POINT_TAP, StepKind.POINT_DRAG, StepKind.POINT_SCROLL)

internal fun b48ActionLabel(kind: StepKind, key: DriveKey? = null): String? = when (kind) {
    StepKind.POINT_TAP -> "Tap on the page"
    StepKind.POINT_DRAG -> "Drag on the page"
    StepKind.POINT_SCROLL -> "Scroll part of the page"
    StepKind.KEY -> key?.let { "Press ${it.wireName}" } ?: "Press key"
    StepKind.TYPE_FOCUSED -> "Type in the focused field"
    StepKind.WAIT -> "Wait"
    else -> null
}

/** The button that this step presses, for the Owner's sheet: in the target's form for a key, else where it has no name. */
internal fun b48PressedButton(kind: StepKind, target: StepTarget?): String? {
    val reached = target?.reached?.takeIf { kind == StepKind.KEY }
    if (reached != null) return reached.name.ifBlank { if (reached.unproved == null) "No name" else UNCONFIRMED_NAME }
    return UNCONFIRMED_NAME.takeIf { target?.unproved != null && target.name.isBlank() && target.role in pressedRoles }
}

private val pressedRoles = setOf("button", "link", "tab", "menuitem")
private const val UNCONFIRMED_NAME = "The name could not be confirmed"

/** The host binds trusted metadata and the live target before offering an approval. */
class ApprovalSummary(
    val sessionId: String,
    val stepId: String,
    val tabId: String,
    val origin: Origin,
    val element: ElementRef,
    val details: ApprovalDetails,
    val requestCommitment: ApprovalRequestCommitment? = null,
) {
    /** Derived from the same exact URI that the request commitment authenticates. */
    val requestOrigin: Origin? get() = requestCommitment?.requestOrigin

    init {
        require(listOf(sessionId, stepId, tabId).all { it.matches(identity) })
        require(details !is ApprovalDetails.AccountChange || details.value != null || requestCommitment != null)
    }

    private val json = buildMap {
        put("action", details.action.wireName)
        put("details", details.json())
        put("element", mapOf("ref" to element.ref, "snapshotId" to element.snapshotId))
        put("origin", origin.value)
        if (requestCommitment != null) put("requestCommitment", requestCommitment.hex)
        put("sessionId", sessionId)
        put("stepId", stepId)
        put("tabId", tabId)
    }

    val canonicalJson: String = canonicalJson(json)
    val digest: String = sha256(canonicalJson)

    fun bytes(): ByteArray = canonicalJson.toByteArray(Charsets.UTF_8)

    internal fun json() = json

    internal fun matches(requirement: PasskeyRequirement?): Boolean = requirement != null &&
        requirement.action == details.action && requirement.origin == origin && requirement.stepSummaryDigest == digest

    private companion object {
        val identity = Regex("[a-zA-Z0-9_-]{1,64}")
    }
}

class ApprovalRequestCommitment private constructor(internal val hex: String, internal val requestOrigin: Origin? = null) {
    override fun equals(other: Any?): Boolean = other is ApprovalRequestCommitment && hex == other.hex
    override fun hashCode(): Int = hex.hashCode()

    /** Keep one binder with the trusted pending request. Only its commitment enters the frame. */
    class Binder {
        private val key = SecretKeySpec(ByteArray(32).also(SecureRandom()::nextBytes), "HmacSHA256")
        private val claimed = AtomicBoolean()

        internal fun bindLease(): Boolean = claimed.compareAndSet(false, true)

        fun commit(canonicalRequest: ByteArray): ApprovalRequestCommitment = commit(canonicalRequest, null)

        internal fun commit(canonicalRequest: ByteArray, requestOrigin: Origin?): ApprovalRequestCommitment = Mac.getInstance("HmacSHA256").run {
            init(key)
            ApprovalRequestCommitment(doFinal(canonicalRequest).hex(), requestOrigin)
        }
    }
}

internal const val MAX_FRAME_TIME_MS = 9_007_199_254_740_991L // Largest integer exact in JavaScript.

private fun reviewList(values: List<String>, allowEmpty: Boolean = false): List<String> {
    require(values.size <= 40 && (allowEmpty || values.isNotEmpty()))
    val reviewed = values.map { reviewText(it) }
    val row = reviewed.joinToString("\n")
    require(!row.containsReviewCardNumber())
    return Collections.unmodifiableList(reviewed)
}

private fun reviewText(value: String, limit: Int = 512, allowEmpty: Boolean = false, multiline: Boolean = false): String {
    require(value.length <= limit && (allowEmpty || value.isNotBlank()))
    require(!value.containsReviewCardNumber())
    require(value.codePoints().allMatch { point ->
        when (Character.getType(point)) {
            Character.CONTROL.toInt() -> multiline && point in setOf(10, 13)
            Character.FORMAT.toInt(), Character.SURROGATE.toInt() -> false
            else -> true
        }
    })
    return value
}

/** Screen the visible digit sequence, including supplementary Unicode variation selectors. */
private fun String.containsReviewCardNumber(): Boolean {
    val screened = buildString {
        this@containsReviewCardNumber.codePoints().forEach { point ->
            if (point !in 0x180B..0x180D && point != 0x180F &&
                point !in 0xFE00..0xFE0F && point !in 0xE0100..0xE01EF
            ) appendCodePoint(point)
        }
    }
    return screened.containsCardNumber(screened.length)
}

internal fun sha256(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).hex()

internal fun ByteArray.hex(): String = buildString(size * 2) {
    val digits = "0123456789abcdef"
    for (byte in this@hex) {
        append(digits[(byte.toInt() and 0xff) shr 4])
        append(digits[byte.toInt() and 0xf])
    }
}

/** B25's closed JSON schema uses sorted ASCII keys, strings, booleans, arrays and safe integers. */
internal fun canonicalJson(value: Any): String = when (value) {
    is Map<*, *> -> value.entries.sortedBy { it.key as String }.joinToString(",", "{", "}") {
        "${canonicalJson(it.key as String)}:${canonicalJson(checkNotNull(it.value))}"
    }
    is List<*> -> value.joinToString(",", "[", "]") { canonicalJson(checkNotNull(it)) }
    is Boolean, is Int, is Long -> value.toString()
    is String -> buildString {
        append('"')
        for (char in value) when (char) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\b' -> append("\\b")
            '\t' -> append("\\t")
            '\n' -> append("\\n")
            '\u000c' -> append("\\f")
            '\r' -> append("\\r")
            in '\u0000'..'\u001f' -> append("\\u00").append(char.code.toString(16).padStart(2, '0'))
            else -> append(char)
        }
        append('"')
    }
    else -> error("Unsupported approval JSON value")
}
