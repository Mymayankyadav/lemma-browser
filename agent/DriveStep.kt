// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import org.lemma.browser.agent.approval.ApprovalRequestCommitment
import org.lemma.browser.agent.approval.ApprovalSummary
import org.lemma.browser.agent.approval.PasskeyPrompt
import org.lemma.browser.agent.approval.VerifiedApprovalProof
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.PasskeyRequirement
import org.lemma.browser.securefill.FillKind
import java.net.URI
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

enum class StepKind {
    NAVIGATE, BACK, FORWARD, RELOAD, TAB_OPEN, TAB_SWITCH, TAB_CLOSE, CLICK, TYPE, SELECT, CHECK, SCROLL, DOWNLOAD, READ_MAP,
    // B48 · Drive any website (lemma-control specs/B48.md § Steps).
    KEY, TYPE_FOCUSED, POINT_TAP, POINT_DRAG, POINT_SCROLL, WAIT,
}

/** B48 · the keys Claude may press. Anything else is refused at the wire. */
enum class DriveKey(val wireName: String) {
    ENTER("Enter"), ESCAPE("Escape"), TAB("Tab"), SHIFT_TAB("Shift+Tab"), BACKSPACE("Backspace"), DELETE("Delete"),
    ARROW_UP("ArrowUp"), ARROW_DOWN("ArrowDown"), ARROW_LEFT("ArrowLeft"), ARROW_RIGHT("ArrowRight"),
    HOME("Home"), END("End"), PAGE_UP("PageUp"), PAGE_DOWN("PageDown"), SPACE("Space"),
    ;

    companion object {
        fun fromWire(name: String): DriveKey? = entries.firstOrNull { it.wireName == name }
    }
}

/** B48 · a point in a screenshot's image pixels (origin top left). */
data class ScreenPoint(val x: Int, val y: Int) {
    init { require(x in 0..MAX && y in 0..MAX) }
    companion object { const val MAX = 4096 }
}

/** B48 · the screenshot a point step was aimed with: `s1`, `s2`, … per Drive session. */
data class ScreenshotRef(val id: String) {
    init { require(id.matches(Regex("s[1-9][0-9]{0,9}"))) }
}

data class ElementRef(val snapshotId: String, val ref: String) {
    init {
        require(snapshotId.matches(Regex("[0-9-]{5,40}:[1-9][0-9]{0,10}")))
        require(ref.matches(Regex("e[1-9][0-9]{0,10}")))
    }
}

enum class ScrollDirection { UP, DOWN }

data class BoundDriveStep(val step: DriveStep, val binding: org.lemma.browser.agent.tabs.DriveTabBinding)

sealed class DriveStep(val kind: StepKind, val action: String = kind.name.lowercase(Locale.ROOT)) {
    internal data object ReadMap : DriveStep(StepKind.READ_MAP)
    internal data object MediaInfo : DriveStep(StepKind.READ_MAP, "media_info")
    data class Navigate(val uri: URI) : DriveStep(StepKind.NAVIGATE)
    data object Back : DriveStep(StepKind.BACK)
    data object Forward : DriveStep(StepKind.FORWARD)
    data object Reload : DriveStep(StepKind.RELOAD)
    data class OpenTab @JvmOverloads constructor(
        val uri: URI,
        val sourceKind: org.lemma.browser.agent.tabs.DriveOpenSource = org.lemma.browser.agent.tabs.DriveOpenSource.STANDALONE,
        val openerRef: String? = null,
        val openerVersion: Long? = null,
    ) : DriveStep(StepKind.TAB_OPEN)
    data class SwitchTab(val tabId: String) : DriveStep(StepKind.TAB_SWITCH)
    data class CloseTab(val tabId: String) : DriveStep(StepKind.TAB_CLOSE)
    data class Click(val target: ElementRef) : DriveStep(StepKind.CLICK)
    data class Type(val target: ElementRef, val text: String) : DriveStep(StepKind.TYPE)
    data class Select(val target: ElementRef, val option: ElementRef) : DriveStep(StepKind.SELECT)
    data class Check(val target: ElementRef, val checked: Boolean = true) : DriveStep(StepKind.CHECK)
    data class Scroll(val direction: ScrollDirection, val viewports: Int = 1) : DriveStep(StepKind.SCROLL)
    data class Download(val target: ElementRef) : DriveStep(StepKind.DOWNLOAD)
    data class SecureFill(val target: ElementRef, val secret: FillKind) : DriveStep(StepKind.TYPE, "secure_fill")

    // B48 · Drive any website. Each is refused by StepRunner.valid until its part lands (specs/B48.md).
    /** Part C: press [key] [repeat] times in the focused element. */
    data class Key(val key: DriveKey, val repeat: Int = 1) : DriveStep(StepKind.KEY)
    /** Part C: type [text] into the focused editable element. */
    data class TypeFocused(val text: String) : DriveStep(StepKind.TYPE_FOCUSED, "type_focused")
    /** Part C: wait [millis] (100..5000), then settle. */
    data class Wait(val millis: Long) : DriveStep(StepKind.WAIT)
    /** Part B: tap [count] times (1 or 2) at [at] in [screenshot]. */
    data class PointTap(val screenshot: ScreenshotRef, val at: ScreenPoint, val count: Int = 1) :
        DriveStep(StepKind.POINT_TAP, "tap")
    /** Part B: press at [from], move to [to], release. */
    data class PointDrag(val screenshot: ScreenshotRef, val from: ScreenPoint, val to: ScreenPoint) :
        DriveStep(StepKind.POINT_DRAG, "drag")
    /** Part B: scroll the scroller under [at] by [dx], [dy] image pixels. */
    data class PointScroll(val screenshot: ScreenshotRef, val at: ScreenPoint, val dx: Int, val dy: Int) :
        DriveStep(StepKind.POINT_SCROLL, "scroll_at")
}

data class DriveTab @JvmOverloads constructor(
    val id: String, val title: String, val openedByChat: Boolean, val selected: Boolean,
    val identity: org.lemma.browser.agent.tabs.DriveTabIdentity? = null,
    val loading: Boolean = false,
)

data class TargetRect(val left: Float, val top: Float, val right: Float, val bottom: Float)

enum class PreviewValueType(val wireName: String, val announcement: String?) {
    FORM("form", null), JSON_STRING("string", "JSON string"), JSON_NUMBER("number", "JSON number"),
    JSON_BOOLEAN("boolean", "JSON boolean"), JSON_NULL("null", "JSON null"),
}

data class PreviewField(
    val name: String,
    val value: String,
    val masked: Boolean,
    val type: PreviewValueType = PreviewValueType.FORM,
)

/** Exact HTTP endpoint supplied by trusted policy for a held write or a state-changing link. */
data class RequestEndpoint(val method: String, val uri: URI) {
    init {
        require(method in setOf("GET", "POST", "PUT", "PATCH", "DELETE") && uri.isWebUri() && uri.rawFragment == null)
    }
}

/** A control by the role and the screened name the page gives it. */
data class StepControl(val role: String, val name: String, val unproved: UnprovedNames? = null)

/**
 * What the page calls a control beside its proved name. Only the checks of a step read it, and no surface shows it.
 * Where [cleared] is false, the page kept a name back because it repeats a secret.
 */
data class UnprovedNames(val names: List<String>, val cleared: Boolean = true)

data class StepTarget(
    val ref: ElementRef,
    val role: String,
    val name: String,
    val type: String,
    val sensitive: Boolean,
    val destination: URI?,
    val formMethod: String?,
    val fields: List<PreviewField>,
    val previewComplete: Boolean,
    val rect: TargetRect,
    val choiceLabel: String? = null,
    val downloadTarget: Boolean = false,
    val requestMethod: String? = null,
    val displayAddress: URI? = null,
    val displaySourceOrigin: String? = null,
    /**
     * B48: the origin of the cross-origin frame the target is in, as the browser itself identified the frame
     * (never iframe.src). Null for the top document. Site list, provider and hand-off rules use it.
     */
    val frameOrigin: String? = null,
    /** Browser-identified enclosing cross-origin frames, from the top toward the recipient. */
    val frameAncestors: List<String> = emptyList(),
    val frameReceiver: FrameReceiver? = null,
    /**
     * What the step acts on besides this: the submit button that Enter presses, or the control a drag ends on.
     */
    val reached: StepControl? = null,
    val unproved: UnprovedNames? = null,
)

/** UI thread. A held click needs the same page mapper as the periodic driving caption. */
internal class DrivingTargetDisplay {
    private var reservation: Any? = null
    private var epoch = 0L

    fun reserve(operation: Any, step: DriveStep, held: Boolean) {
        if (!held || step !is DriveStep.Click) return
        reservation = operation
        // A pending caption can arrive even after the click finishes. Require a new lookup then.
        epoch++
    }

    fun release(operation: Any) {
        if (reservation === operation) reservation = null
    }

    fun <T> locate(current: () -> Boolean, lookup: () -> CompletableFuture<T?>): CompletableFuture<T?> {
        val started = epoch
        fun available() = reservation == null && started == epoch && current()
        if (!available()) return CompletableFuture.completedFuture(null)
        return lookup().thenApply { reply -> reply?.takeIf { available() } }
    }
}

/** Gecko uses a 53-bit browsing context ID for a child. The top document has no FrameReceiver. */
data class FrameReceiver(val id: Long, val document: String) {
    init { require(childId(id) != null) }

    internal fun matches(rawId: Any?, rawDocument: Any?): Boolean =
        childId(rawId) == id && rawDocument == document

    internal companion object {
        // Both native ports carry JSON text. Android decodes these integer literals as Int or Long.
        // optInt discards process bits and optLong also accepts strings and fractional numbers.
        fun childId(value: Any?): Long? = when (value) {
            is Int -> value.toLong()
            is Long -> value
            else -> null
        }?.takeIf { it in 1L..9_007_199_254_740_991L }
    }
}

data class StepContext(
    val step: DriveStep,
    val tabId: String,
    val page: URI,
    val destination: URI? = null,
    val target: StepTarget? = null,
    val displaySourceOrigin: String? = page.screenedDriveOrigin()?.takeIf { target == null || target.displaySourceOrigin == it },
    val displayDestinationOrigin: String? = destination?.screenedDriveOrigin(),
    /** Supplied by the runner only while evaluating an owned native step. */
    val approvalStepId: String? = null,
    val requestCommitment: ApprovalRequestCommitment? = null,
    val approvalRequestBinder: ApprovalRequestCommitment.Binder? = null,
    /** Set by the runner after the browser has suspended and screened a discovered write. */
    val capturedScriptWrite: Boolean = false,
    /** Decoder-backed proof from this live page. Null means that the target is unproven or ordinary. */
    val mediaDownload: MediaDownloadEvidence? = null,
    /**
     * B48: the origin the browser itself holds for the cross-origin frame under a point step that found no element
     * to act on. Only a payment, sign-in or human-check frame can be acted on (with its hand-off); never iframe.src.
     */
    val frameOrigin: String? = null,
    /** For tab_open, tabId belongs to the future child. The live page and its version belong to this source. */
    internal val openSource: org.lemma.browser.agent.tabs.DriveTabBinding? = null,
)

/** The same step on the other control it reaches, or null. Enter presses a button of the target's own form. */
internal fun StepContext.onReachedControl(): StepContext? {
    val control = target?.reached ?: return null
    if (step !is DriveStep.PointDrag) {
        return copy(target = target.copy(role = control.role, name = control.name, type = "submit", reached = null,
            unproved = control.unproved))
    }
    // Only the control's role and name are known. A link without its address counts as a button.
    val role = if (control.role == "link") "button" else control.role
    return copy(destination = null, target = target.copy(role = role, name = control.name, type = "", destination = null,
        formMethod = null, fields = emptyList(), downloadTarget = false, requestMethod = null, reached = null,
        unproved = control.unproved))
}

internal fun DriveStep.OpenTab.prepareOpenContext(
    child: String, page: URI, source: org.lemma.browser.agent.tabs.DriveTabBinding?,
    showSource: Boolean, showDestination: Boolean,
) = StepContext(this, child, page, uri,
    displaySourceOrigin = page.screenedDriveOrigin(showSource),
    displayDestinationOrigin = uri.screenedDriveOrigin(showDestination),
    openSource = source,
)

@ConsistentCopyVisibility
data class MediaDownloadEvidence internal constructor(val hasLicenceHint: Boolean)

/**
 * The element a click-like step acts on: a ref click's own ref, or the element the browser resolved a tap at a point
 * to (B48 Part B Done 4: it is judged, approved and request-gated exactly as the ref click on that element). A tap
 * that resolved to no element has none, and so is never offered a click's approval.
 */
internal fun DriveStep.clickTargetRef(target: StepTarget?): ElementRef? = when (this) {
    is DriveStep.Click -> this.target
    is DriveStep.PointTap -> target?.ref
    else -> null
}

/**
 * Whether [next], prepared again at the same point, is still the element that was authorized here. A page names each
 * node once per document, so the node, its document, its frame and everything it was reviewed with must be equal.
 * Only the snapshot's counter and the rectangle belong to one preparation alone.
 */
internal fun StepTarget.isSameTapTarget(next: StepTarget): Boolean {
    fun document(target: StepTarget) = target.ref.snapshotId.substringBeforeLast(':')
    return ref.ref == next.ref.ref && document(this) == document(next) && next == copy(ref = next.ref, rect = next.rect)
}

/** Whether [next], prepared again for this step, has everything this one was authorized with, apart from its place. */
internal fun StepContext.isSameStep(next: StepContext): Boolean {
    val first = target ?: return this == next
    val again = next.target ?: return false
    return first.isSameTapTarget(again) && next.copy(target = first) == this
}

internal fun RequestEndpoint.matchesGetLink(context: StepContext): Boolean {
    val clickRef = context.step.clickTargetRef(context.target) ?: return false
    val target = context.target ?: return false
    val address = uri.toASCIIString()
    return method == "GET" && target.ref == clickRef && target.role == "link" && target.formMethod == null &&
        target.previewComplete && (target.requestMethod == null || target.requestMethod == method) &&
        context.destination?.toASCIIString() == address && target.destination?.toASCIIString() == address
}

interface PreparedBrowserStep {
    val context: StepContext
    /** Verify that the prepared target and its preview still match the current document. */
    fun screenPresentation(): CompletionStage<Boolean> = CompletableFuture.completedFuture(false)
    /** The adapter may withdraw a source origin if the document later identifies it as private. */
    val auditOrigin: String? get() = context.displaySourceOrigin
    /** Screen the prepared document again after the guard finishes, for the imminent audit row. */
    fun screenAuditOrigin(): CompletionStage<String?> = CompletableFuture.completedFuture(null)
    /**
     * The runner's live answer for a new preparation of this same step, for a gesture that needs a second input.
     * An adapter that was given none has no authority for that input.
     */
    fun authorizeRepeat(allows: (StepContext) -> Boolean) = Unit
}

/** Trusted in-process adapter. Tool calls supply only typed DriveStep values. */
interface DriveBrowser {
    fun enableSecureFill() = Unit
    fun observeSecurePromptFocus(ownsFocus: () -> Boolean) = Unit
    fun needsOwnerAfterSecureFill(): Boolean = false
    fun isAvailable(): Boolean
    /** The owner can use the page keyboard after a handoff, takeover or stop. */
    fun onDriveModeChanged(mode: DriveMode) = Unit
    fun tabs(): List<DriveTab>
    val requiresTabBinding: Boolean get() = false
    fun currentTabBinding(): org.lemma.browser.agent.tabs.DriveTabBinding? = null
    fun observeTabBoundary(observer: (interrupt: Boolean) -> Unit) = Unit
    fun clearStepVisuals() = Unit
    fun prepare(step: DriveStep): CompletionStage<PreparedBrowserStep?>
    fun hasDownloadProgress(): Boolean = false
    /**
     * B48 · true only when [step] is a point step whose screenshot is one the seat still holds for the active tab and
     * contains every point of the step. Anything else is false: a point step is refused until it can be bound.
     */
    fun knowsScreenshot(step: DriveStep): Boolean = false
    /** B48 · why the browser refused the last [prepare] or [perform] (`stale_screenshot`, `not_focused`, …), once. */
    fun takeRefusal(): String? = null
    /**
     * True, once, when the last [perform] sent nothing to the page and lost only the target's place or the page's
     * answer after [prepare]. The runner may then prepare the same step once more.
     */
    fun takeUnsent(): Boolean = false
    /** B50 · why [step] can no longer open from its opener (`missing_opener`, `stale_opener`), or null when it can. */
    fun openRefusal(step: DriveStep.OpenTab): String? = null
    /**
     * B48 Part C · after [step] was delivered and checked, wait until the page is quiet (nothing in flight, no
     * change for 500 ms, at most 8 s) and report what changed. A browser without evidence reports `settled = false`.
     */
    fun settle(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletionStage<StepSettlement> =
        CompletableFuture.completedFuture(StepSettlement())
    /** Complete with [SensitiveEditorRefusal] if a live editor no longer allows safe typing. */
    fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletionStage<Boolean>
    fun holdRequest(
        step: PreparedBrowserStep,
        network: GuardLease,
        expected: RequestEndpoint?,
        armRedirect: (URI, URI) -> CompletionStage<GuardLease?>,
    ): CompletionStage<RequestApprovalLease?> = CompletableFuture.completedFuture(network as? RequestApprovalLease)
    /** Capture one same-origin script write for a fresh policy check before presenting an Ask. */
    fun holdLiveWrite(
        step: PreparedBrowserStep,
        network: GuardLease,
        armRedirect: (URI, URI) -> CompletionStage<GuardLease?>,
    ): CompletionStage<RequestApprovalLease?> = CompletableFuture.completedFuture(null)
    fun cancelInput()
}

class SensitiveEditorRefusal : RuntimeException()

/** Arms the host's request rules around a prepared browser step. */
fun interface DriveGuard {
    fun arm(context: StepContext): CompletionStage<GuardLease?>
}

/** finish checks the requests produced by the step. cancel revokes its outstanding approvals. */
interface GuardLease {
    fun finish(): CompletionStage<Boolean>
    fun cancel()
}

sealed interface StepPermission {
    data object Allow : StepPermission
    /** No owner prompt is needed, but only the screened, held request may be sent. */
    data class AllowRequest(val expectedWrite: RequestEndpoint) : StepPermission
    data object Block : StepPermission
    data class Ask(
        val sessionKey: String? = null,
        val sessionOrigins: List<String> = emptyList(),
        val awaitRequest: Boolean = false,
        val expectedWrite: RequestEndpoint? = null,
        val captureLiveWrite: Boolean = false,
    ) : StepPermission
    data class Passkey(
        val summary: ApprovalSummary,
        val requirement: PasskeyRequirement,
        val expectedWrite: RequestEndpoint? = null,
    ) : StepPermission
    data class YourTurn(val prompt: String, val explanation: String) : StepPermission
}

fun interface DrivePolicy {
    fun evaluate(context: StepContext): StepPermission
}

enum class StepOutcome {
    APPLIED, BLOCKED, PAUSED, YOUR_TURN, FAILED, FILLED, DECLINED, EXPIRED;

    val wireName: String get() = name.lowercase(Locale.ROOT)
}

data class StepChanges(
    val url: Boolean = false,
    val title: Boolean = false,
    val content: Boolean = false,
)

/** What settling a step found. [settled] is false when the page did not go quiet within the cap or nothing proved it. */
data class StepSettlement(val changed: StepChanges = StepChanges(), val settled: Boolean = false)

data class StepResult @JvmOverloads constructor(
    val kind: StepKind,
    val outcome: StepOutcome,
    val action: String = kind.name.lowercase(Locale.ROOT),
    val changed: StepChanges = StepChanges(),
    val settled: Boolean = false,
    /** Why a step was refused: `stale_screenshot`, `secure_field`, `not_focused`, `human_check`, … (specs/B48.md § Results). */
    val code: String? = null,
    val page: org.lemma.browser.agent.tabs.DriveTabBinding? = null,
)

data class SecureFillEvidence(val stepSummaryDigest: String, val signature: String)

data class DriveAuditEvent(
    val kind: StepKind,
    val tabId: String?,
    val origin: String?,
    val outcome: StepOutcome,
    val action: String = kind.name.lowercase(Locale.ROOT),
    val secureFillEvidence: SecureFillEvidence? = null,
    val approval: VerifiedApprovalProof? = null,
    /** B48: the key a `key` step pressed, from the step itself and never inferred from its action family. */
    val key: DriveKey? = null,
)

/** Record synchronously before the corresponding result can leave the runner. */
fun interface DriveAudit {
    fun record(event: DriveAuditEvent)
}

interface DriveScheduler {
    fun nowMillis(): Long
    fun after(delayMillis: Long, action: () -> Unit): AutoCloseable
    fun dispatch(action: () -> Unit)
}

enum class DriveMode { DRIVING, WAITING_FOR_YOU, YOUR_TURN, YOU_ARE_DRIVING, STOPPED }
enum class PauseReason { TOUCH, KEY, KEYBOARD, LEFT, LOCKED, PICTURE_IN_PICTURE, TAKE_OVER, WINDOW_FOCUS, ACTIVITY_STOP }

/** Preserve legacy departure callbacks unless this exact secure prompt owns the foreground. */
internal fun driveLifecycleReason(reason: PauseReason, trustedPrompt: Boolean): PauseReason =
    if (!trustedPrompt && reason in setOf(PauseReason.WINDOW_FOCUS, PauseReason.ACTIVITY_STOP)) PauseReason.LEFT else reason
enum class ApprovalChoice { ALLOW_ONCE, ALLOW_FOR_SESSION, BLOCK }

data class DriveApproval(
    val id: Long,
    val kind: StepKind,
    val target: StepTarget?,
    val displayAddress: String?,
    val allowForSession: Boolean,
    val shownAt: Long,
    val expiresAt: Long,
    val sessionOrigins: List<String> = emptyList(),
    val textToEnter: String? = null,
    val checked: Boolean? = null,
    /** B48: the exact step being approved, so the Owner's sheet can show its crop and key (Part F). */
    val step: DriveStep? = null,
)

data class DriveHandOff(val prompt: String, val explanation: String, val target: StepTarget?)

data class DriveState(
    val mode: DriveMode,
    val pauseReason: PauseReason? = null,
    val approval: DriveApproval? = null,
    val handOff: DriveHandOff? = null,
    val activeTarget: StepTarget? = null,
    val passkeyApproval: PasskeyPrompt? = null,
    /** The exact step a passkey approval is for, and its prepared target, so the seat can present a point step's crop (B48 Part F). */
    val passkeyStep: DriveStep? = null,
    val passkeyTarget: StepTarget? = null,
)

internal fun URI.driveOrigin(): String = URI(scheme, null, host, port, null, null, null).toASCIIString()

internal fun URI.httpsDriveOrigin(): Origin? {
    if (!isWebUri() || scheme != "https") return null
    val originPort = if (port == -1 || port == 443) "" else ":$port"
    return Origin.parse("https://${host.lowercase(Locale.ROOT)}$originPort")
}

/** Guard and rule inputs retain the URI. Only an origin cleared for display may enter native output. */
internal fun URI.screenedDriveOrigin(visible: Boolean = true): String? =
    if (visible) driveOrigin().takeUnless(String::containsCardNumber) else null

// Match the page map's card screening without changing the original display text.
private val invisibleMarks = Regex("[\\p{Cf}\\p{Cc}\u034f\u115f\u1160\u17b4\u17b5\u180b-\u180d\u2800\u3164\ufe00-\ufe0f\uffa0]")
private val spaces = Regex("\\p{Z}+")
private val groupingDash = Regex("[\\p{Pd}\u2053\u207B\u208B\u2212]")
private val numericGlyph = Regex("\\p{N}")
private val decimalDigits = Regex("\\p{Nd}+")
private val cardNumber = Regex("(?<![0-9])(?:[0-9][ -]*){12,18}[0-9](?![0-9])")

internal fun String.containsCardNumber(): Boolean = containsCardNumber(8192)

internal fun String.containsCardNumber(limit: Int): Boolean {
    val text = take(limit).replace('\t', ' ').replace('\r', ' ').replace('\n', ' ')
        .replace(invisibleMarks, "").replace(spaces, " ").replace(groupingDash, "-")
    val folded = numericGlyph.replace(text) { glyph ->
        val normalized = Normalizer.normalize(glyph.value, Normalizer.Form.NFKC)
        // Use one ASCII digit for each Unicode decimal, including supplementary glyphs.
        if (decimalDigits.matches(normalized)) {
            "0".repeat(Character.codePointCount(normalized, 0, normalized.length))
        } else "\u0000"
    }
    return cardNumber.containsMatchIn(folded)
}
