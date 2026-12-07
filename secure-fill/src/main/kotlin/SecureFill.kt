// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.securefill

import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.PreparedBrowserStep
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Origin
import java.time.Clock
import java.util.concurrent.CompletionStage

enum class FillKind(internal val action: ActionClass, val wireName: String) {
    CODE(ActionClass.SECRET_FILL_CODE, "code"),
    PASSWORD(ActionClass.SECRET_FILL_PASSWORD, "password"),
}

enum class FillChoice { APPROVE, DECLINE, YOUR_TURN }

/** Only the trusted sheet receives SMS metadata. Every code is represented by the same mask. */
data class FillSheetRequest(
    val site: Origin,
    val kind: FillKind,
    val sender: String?,
    val codeExpiresAtMillis: Long?,
    val maskedCode: String?,
)

fun interface FillSheet {
    fun show(request: FillSheetRequest, finished: CompletionStage<Unit>): CompletionStage<FillChoice>
}

fun interface ApprovalSigner {
    /** Sign these exact bytes using per-use owner authentication. A null signature means declined. */
    fun sign(frame: ByteArray, finished: CompletionStage<Unit>): CompletionStage<ByteArray?>
}

fun interface ApprovalVerifier {
    /** Verify against the enrolled approval key for this owner and phone. */
    fun verifies(ownerId: String, phoneId: String, frame: ByteArray, signature: ByteArray): Boolean
}

class ReceivedCode(
    val origin: Origin,
    val sender: String,
    val arrivedAtMillis: Long,
    digits: CharArray,
) {
    // Ownership of the array transfers to the browser, which wipes it when the operation ends.
    internal val digits = CodeDigits(digits)
}

internal class CodeDigits(private val digits: CharArray) {
    val size get() = digits.size
    fun digitAt(index: Int): Int = digits[index].digitToInt()
    fun valid() = size in 4..8 && digits.all { it in '0'..'9' }
    fun occursIn(text: String): Boolean =
        (0..text.length - size).any { start -> digits.indices.all { text[start + it] == digits[it] } }
    fun wipe() = digits.fill('\u0000')
}

fun interface CodeSource {
    /**
     * Supply only the SMS shared by the owner for this origin. The host keeps each delivery bound
     * to its original request, with stable sender and arrival time, and drops it on host restart.
     */
    fun request(origin: Origin, finished: CompletionStage<Unit>): CompletionStage<ReceivedCode?>
}

/** The approved, focused Gecko virtual field for the host's Android Autofill request. */
class PasswordTarget internal constructor(
    val origin: Origin,
    val field: ElementRef,
    val tabId: String,
    val virtualId: Int,
)

fun interface PasswordFill {
    /** Request Android Autofill for this virtual field. True confirms the request reached the manager. */
    fun fill(
        target: PasswordTarget,
        stillAuthorized: () -> Boolean,
        finished: CompletionStage<Unit>,
    ): CompletionStage<Boolean>
}

/** Explicit host opt-in, shared by its Drive seats. B22's passkey flag must also be enabled. */
class SecureFill(
    internal val codeSource: CodeSource,
    internal val passwordFill: PasswordFill,
    internal val sheet: FillSheet,
    internal val signer: ApprovalSigner,
    internal val verifier: ApprovalVerifier,
    internal val clock: Clock = Clock.systemUTC(),
    /** True only while the host has verified that this operation's trusted prompt owns focus. */
    internal val trustedPromptHasFocus: () -> Boolean = { false },
) {
    private data class Delivery(val sender: String, val arrivedAt: Long)

    internal fun now(): Long = synchronized(used) {
        latestWallTime = maxOf(latestWallTime, clock.millis())
        latestWallTime
    }

    internal fun wasUsed(code: ReceivedCode): Boolean = synchronized(used) {
        Delivery(code.sender, code.arrivedAtMillis) in used
    }

    internal fun claim(code: ReceivedCode): Boolean = synchronized(used) {
        val now = now()
        used.removeAll { now >= it.arrivedAt + CODE_LIFETIME_MS }
        now >= code.arrivedAtMillis && now < code.arrivedAtMillis + CODE_LIFETIME_MS &&
            used.add(Delivery(code.sender, code.arrivedAtMillis))
    }

    internal companion object {
        private val used = mutableSetOf<Delivery>()
        private var latestWallTime = 0L
        const val CODE_LIFETIME_MS = 600_000L
        const val APPROVAL_LIFETIME_MS = 60_000L
    }
}

/** A live browser-owned target. This capability is never constructed from chat-supplied metadata. */
internal interface PreparedSecureFill : PreparedBrowserStep {
    val targetBinding: String
    val boxes: Int
    fun isCurrent(): CompletionStage<Boolean>
    fun typeCode(digits: CodeDigits, input: SecureInput): CompletionStage<Boolean>
    fun fillPassword(
        requestDataset: (virtualId: Int, stillAuthorized: () -> Boolean) -> CompletionStage<Boolean>,
        input: SecureInput,
        finished: CompletionStage<Unit>,
    ): CompletionStage<Boolean>
    /** Revoke the editor immediately and acknowledge retirement in the renderer. */
    fun revokeInput(): CompletionStage<Boolean>
}

internal class SecureInput(
    val remainingMillis: () -> Long,
    /** Call immediately before a native write that may reach the page. */
    val beginDelivery: () -> Long,
) {
    companion object {
        // secure-input.js caps the lifetime of each renderer write proof at this interval.
        const val DELIVERY_WINDOW_MS = 1_500L
    }
}

/** A new Gecko document cannot prove that it redacts values from a previous document. */
internal class FillExposureBoundary {
    private data class Document(val tabId: String, val epoch: Long)
    private var protected: Document? = null

    fun permits(tabId: String, epoch: Long): Boolean =
        protected == null || protected == Document(tabId, epoch)

    fun protect(tabId: String, epoch: Long): Boolean {
        if (!permits(tabId, epoch)) return false
        protected = Document(tabId, epoch)
        return true
    }
}
