// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeFormatter
import org.lemma.browser.agent.DriveAudit
import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DriveKey
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.approval.b48ActionLabel

internal enum class DriveBandAction { TAKE_OVER, GIVE_BACK }

/** The measured container, excluding insets, must have room for both Stop controls. */
internal data class DriveTaskColumns(val page: Int, val chat: Int) {
    companion object {
        fun measure(width: Int, density: Float): DriveTaskColumns? {
            if (density <= 0 || !density.isFinite() || width < 840 * density) return null
            val chat = minOf(width / 2, (428 * density).toInt())
            return DriveTaskColumns(width - chat, chat)
        }
    }
}

/** Display metadata from the authenticated task channel. Never an instruction or a permission. */
data class DriveStepProgress(val step: Int, val total: Int, val title: String, val line: String) {
    init {
        require(total in 1..60 && step in 1..total)
        require(title.isNotBlank() && title.codePointCount(0, title.length) <= 40)
        require(line.isNotBlank() && line.codePointCount(0, line.length) <= 80)
        require((title + line).none { it.isISOControl() || it in '\u2028'..'\u202e' || it in '\u2066'..'\u2069' })
    }

    override fun toString() = "Task step $step of $total"
}

internal data class DriveBandPresentation(
    val title: String,
    val detail: String,
    val amber: Boolean = false,
    val action: DriveBandAction? = null,
    val progress: DriveStepProgress? = null,
) {
    val announcement: String get() = listOf(title, detail).filter(String::isNotBlank).joinToString(" · ")
}

internal fun driveBandPresentation(
    mode: DriveMode,
    client: String,
    task: String,
    remainingMillis: Long,
    ownerPrompt: String?,
): DriveBandPresentation? = when (mode) {
    DriveMode.DRIVING -> {
        val remainingMinutes = if (remainingMillis <= 0) 0 else 1 + (remainingMillis - 1) / 60_000
        val detail = listOf(task, "$remainingMinutes min").filter(String::isNotBlank).joinToString(" · ")
        DriveBandPresentation("$client is driving", detail, action = DriveBandAction.TAKE_OVER)
    }
    DriveMode.WAITING_FOR_YOU ->
        DriveBandPresentation("Waiting for you", "$client is paused", amber = true, action = DriveBandAction.TAKE_OVER)
    DriveMode.YOUR_TURN -> DriveBandPresentation(
        "Your turn",
        ownerPrompt?.takeIf(String::isNotBlank)?.replaceFirstChar { it.lowercase() } ?: "$client is paused",
        amber = true,
    )
    DriveMode.YOU_ARE_DRIVING -> DriveBandPresentation("$client is paused", task, action = DriveBandAction.GIVE_BACK)
    DriveMode.STOPPED -> null
}

/** Only a working strip can display a host step. Blocked, waiting and owner text stays local. */
internal fun DriveBandPresentation.withStep(progress: DriveStepProgress?): DriveBandPresentation =
    if (progress == null || amber || action != DriveBandAction.TAKE_OVER) this
    else copy(title = progress.title, detail = if (progress.total > 6) {
        "${progress.step} of ${progress.total} · ${progress.line}"
    } else progress.line, progress = progress)

/** Starts once per owner handoff. A refresh cannot extend the deadline. */
internal class YourTurnTimeout {
    private var waiting = false
    private var deadline: Long? = null

    fun update(waiting: Boolean, now: Long, line: Boolean = false) {
        if (this.waiting == waiting) return
        this.waiting = waiting
        deadline = if (waiting) now + (if (line) 1_800_000L else 600_000L) else null
    }

    fun expired(now: Long): Boolean {
        if (now < (deadline ?: return false)) return false
        deadline = null
        return true
    }
}

/** A trusted host can report one app launch for a particular, still-visible checkout. */
internal class PaymentLaunchSignal {
    private class Checkout(val prompt: Any, var reported: Boolean = false)
    private var current: Checkout? = null
    val reported: Boolean get() = current?.reported == true

    fun update(prompt: Any?) {
        if (current?.prompt !== prompt) current = prompt?.let { Checkout(it) }
    }

    fun acknowledgement(): (() -> Boolean)? {
        val checkout = current ?: return null
        return acknowledge@{
            if (current !== checkout || checkout.reported) return@acknowledge false
            checkout.reported = true
            true
        }
    }
}

/** A display of the runtime's own deadline, rounded up until its last millisecond. */
internal class ApprovalCountdown(remainingMillis: Long) {
    val seconds = if (remainingMillis <= 0) 0 else 1 + (remainingMillis - 1) / 1_000
    val expired: Boolean get() = seconds == 0L
    val finalMinute: Boolean get() = seconds in 1L..60L
    val display: String get() = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"

    fun announcement(label: String): String = "$label, ${seconds / 60} minutes ${seconds % 60} seconds"
}

internal data class DriveActivityEntry(
    val kind: StepKind, val origin: String?, val outcome: StepOutcome,
    val key: DriveKey? = null, val localizedLabel: String? = null,
    val time: String? = null, val repetitions: Int = 1,
    val localPicture: Int? = null,
) {
    val label: String get() = when (kind) {
        StepKind.NAVIGATE -> "Open page"
        StepKind.BACK -> "Go back"
        StepKind.FORWARD -> "Go forward"
        StepKind.RELOAD -> "Reload page"
        StepKind.TAB_OPEN -> "Open tab"
        StepKind.TAB_SWITCH -> "Switch tab"
        StepKind.TAB_CLOSE -> "Close tab"
        StepKind.CLICK -> "Click element"
        StepKind.TYPE -> if (outcome == StepOutcome.FILLED) "Fill field" else "Type in field"
        StepKind.SELECT -> "Select option"
        StepKind.CHECK -> "Change checkbox"
        StepKind.SCROLL -> "Scroll page"
        StepKind.DOWNLOAD -> "Download file"
        StepKind.READ_MAP -> "Read page"
        StepKind.KEY, StepKind.TYPE_FOCUSED, StepKind.POINT_TAP, StepKind.POINT_DRAG,
        StepKind.POINT_SCROLL, StepKind.WAIT -> localizedLabel ?: checkNotNull(b48ActionLabel(kind, key))
    }

    val description: String get() = if (time == null) label else {
        val words = when (kind) {
            StepKind.NAVIGATE -> "Opened the page"
            StepKind.BACK -> "Went back"
            StepKind.FORWARD -> "Went forward"
            StepKind.RELOAD -> "Loaded it again"
            StepKind.TAB_OPEN -> "Opened a page"
            StepKind.TAB_SWITCH -> "Went to this page"
            StepKind.TAB_CLOSE -> "Closed a page"
            StepKind.CLICK -> "Pressed a button"
            StepKind.TYPE, StepKind.TYPE_FOCUSED -> if (outcome == StepOutcome.FILLED) "Filled a field" else "Typed in a field"
            StepKind.SELECT -> "Chose an option"
            StepKind.CHECK -> "Ticked a box"
            StepKind.SCROLL -> "Scrolled"
            StepKind.DOWNLOAD -> "Downloaded a file"
            StepKind.READ_MAP -> "Read the page"
            StepKind.KEY -> "Pressed a key"
            StepKind.POINT_TAP -> "Tapped the page"
            StepKind.POINT_DRAG -> "Dragged on the page"
            StepKind.POINT_SCROLL -> "Scrolled a part"
            StepKind.WAIT -> "Waited"
        }
        // A blocked or failed step did not happen.
        val action = if (outcome == StepOutcome.APPLIED || outcome == StepOutcome.FILLED) words else label
        if (repetitions == 1) action else "$action, $repetitions times"
    }

    private val status: String? get() = when (outcome) {
        StepOutcome.APPLIED, StepOutcome.FILLED -> null
        StepOutcome.BLOCKED -> "Blocked"
        StepOutcome.PAUSED -> "Paused"
        StepOutcome.YOUR_TURN -> "Your turn"
        StepOutcome.FAILED -> "Failed"
        StepOutcome.DECLINED -> "Declined"
        StepOutcome.EXPIRED -> "Expired"
    }
    val detail: String get() = listOfNotNull(time, origin, status).joinToString(" · ")
    internal val pageLine: String get() = listOfNotNull(time, description, status).joinToString(" · ")
}

/** Mirrors the host's What Claude saw audit for the current Drive session. Use on the Drive UI thread. */
class DriveActivityLog internal constructor(private val clock: Clock, private val audit: DriveAudit) : DriveAudit {
    constructor(audit: DriveAudit) : this(Clock.systemDefaultZone(), audit)

    private data class Timed(val tab: String?, val at: Instant, val step: DriveActivityEntry)
    private val entries = mutableListOf<Timed>()
    private val formatter = DateTimeFormatter.ofPattern("H:mm").withZone(clock.zone)
    private val listeners = mutableSetOf<() -> Unit>()
    private var opened = 0
    private var read = 0
    private var typed = 0

    internal val steps: List<DriveActivityEntry> get() = entries.map { it.step }
    internal val blocked: Boolean get() = entries.lastOrNull()?.step?.outcome == StepOutcome.BLOCKED

    /** The claim is captured before audit and redeemed only by the matching accepted read. */
    internal val nextIndex: Int get() = entries.size
    internal val retainedPictures = mutableSetOf<Int>()
    internal fun readRecorded(index: Int, tab: String): Boolean =
        index == entries.lastIndex && entries.lastOrNull()?.let {
            it.tab == tab && it.step.kind == StepKind.READ_MAP && it.step.outcome == StepOutcome.APPLIED
        } == true

    /** The list and per-page rows use the same accepted audit events, including their original time. */
    internal fun timeline(tab: String? = null): List<DriveActivityEntry> = buildList<DriveActivityEntry> {
        var previous: Timed? = null
        for ((index, entry) in entries.withIndex()) {
            if (tab != null && entry.tab != tab) continue
            val slot = index.takeIf { it in retainedPictures }
            if (previous?.tab == entry.tab && previous?.step == entry.step && slot == null && last().localPicture == null) {
                val last = removeAt(lastIndex)
                add(last.copy(repetitions = last.repetitions + 1, localPicture = slot))
            } else add(entry.step.copy(time = formatter.format(entry.at), localPicture = slot))
            previous = entry
        }
    }

    internal val elapsed: String get() {
        val start = entries.firstOrNull()?.at ?: return "0 minutes"
        val minutes = Duration.between(start, entries.last().at).toMinutes().coerceAtLeast(0)
        return if (minutes == 1L) "1 minute" else "$minutes minutes"
    }

    internal val coverage: String? get() {
        val pages = entries.mapNotNull { it.tab }.distinct().size
        val sites = entries.mapNotNull { it.step.origin }.distinct().size
        if (pages == 0 || sites == 0) return null
        return "$pages ${if (pages == 1) "page" else "pages"} on $sites ${if (sites == 1) "site" else "sites"}"
    }

    internal val summary: String get() = listOfNotNull(
        opened.takeIf { it > 0 }?.let { "Opened $it ${if (it == 1) "tab" else "tabs"}" },
        read.takeIf { it > 0 }?.let { "read $it ${if (it == 1) "page" else "pages"}" },
        typed.takeIf { it > 0 }?.let { "typed $it ${if (it == 1) "field" else "fields"}" },
    ).joinToString(" · ").replaceFirstChar { it.uppercase() }.ifEmpty {
        if (entries.isEmpty()) "No activity yet" else "${entries.size} ${if (entries.size == 1) "step" else "steps"}"
    }

    override fun record(event: DriveAuditEvent) = record(event, event.key)

    /** Only the trusted runner may associate a typed key with its own audit event. */
    internal fun record(event: DriveAuditEvent, key: DriveKey?) {
        require(key == null || event.kind == StepKind.KEY)
        audit.record(event)
        if (event.outcome == StepOutcome.APPLIED) when (event.kind) {
            StepKind.TAB_OPEN -> opened++
            StepKind.READ_MAP -> read++
            StepKind.TYPE -> typed++
            else -> Unit
        }
        entries += Timed(event.tabId, clock.instant(), DriveActivityEntry(event.kind, event.origin, event.outcome, key))
        // Presentation failure cannot replace any result from the underlying audit.
        listeners.toList().forEach { listener -> runCatching(listener) }
    }

    internal fun observe(listener: () -> Unit): AutoCloseable {
        listeners += listener
        return AutoCloseable { listeners -= listener }
    }
}

/** Display details from a confirmation the host has independently received. */
data class DriveOrderConfirmation(
    val merchant: String,
    val items: List<String>,
    val total: String,
    val orderNumber: String? = null,
    val delivery: String? = null,
) {
    companion object {
        /** Never guess the year or weekday of an unlabelled or partial arrival date. */
        internal fun arrivalDate(words: String?): java.time.LocalDate? {
            if (words == null) return null
            val named = DateTimeFormatter.ofPattern("EEEE d MMMM uuuu", java.util.Locale.ENGLISH)
                .withResolverStyle(java.time.format.ResolverStyle.STRICT)
            return sequenceOf(DateTimeFormatter.ISO_LOCAL_DATE, named).mapNotNull { format ->
                runCatching { java.time.LocalDate.parse(words, format) }.getOrNull()
            }.firstOrNull()
        }
    }

    internal fun visibleFor(mode: DriveMode, paymentActive: Boolean): Boolean =
        !paymentActive && (mode == DriveMode.STOPPED || mode == DriveMode.YOU_ARE_DRIVING)

    internal fun details(): List<Pair<String, String>> = listOfNotNull(
        orderNumber?.let { "Order" to it },
        "Site" to merchant,
        items.takeIf { it.isNotEmpty() }?.let { "Items" to it.joinToString("\n") },
        "Total" to total,
        delivery?.let { "Delivery" to it },
    )
}

/** Native group inventory. Private titles and previews are never exposed by this presentation. */
data class DriveGroupRow @JvmOverloads constructor(
    val ref: String, val number: String, val profile: org.lemma.browser.agent.tabs.DriveTabProfile,
    val selected: Boolean, val loading: Boolean, val opener: String?, val activity: String?,
    val history: String? = null,
) {
    val badge: String get() = "${if (profile == org.lemma.browser.agent.tabs.DriveTabProfile.PRIVATE) "Private" else "Personal"} $number"
    val preview: String get() = if (profile == org.lemma.browser.agent.tabs.DriveTabProfile.PRIVATE) "Preview hidden" else ""
    val state: String get() = listOfNotNull(if (selected) "Selected" else null,
        activity?.takeIf { it.isNotBlank() } ?: if (loading) "Loading" else "Ready").joinToString(" · ")

    /** The words of the tab's tile and of its row in Drive activity, with the page [title] after the number when there is one. */
    fun tileWords(title: String? = null) = words(badge, plainTitle(title), preview, state)
    fun activityWords(title: String? = null) = listOfNotNull(words(badge, plainTitle(title), state), history).joinToString("\n")
    private fun words(vararg parts: String?) = parts.filterNot { it.isNullOrEmpty() }.joinToString(" · ")
    companion object {
        /** A page can put anything in its title. It is shown as one line of plain text, or not at all. */
        fun plainTitle(title: String?): String? = title
            ?.map { if (it.isWhitespace()) ' ' else it }
            ?.filterNot { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }?.joinToString("")
            ?.split(' ')?.filter(String::isNotEmpty)?.joinToString(" ")
            ?.takeIf { value -> value.any { it != ' ' && it.category != CharCategory.FORMAT } }
            ?.let { it.substring(0, it.offsetByCodePoints(0, minOf(120, it.codePointCount(0, it.length)))) }
    }
}
data class DriveGroupPresentation(val task: String, val rows: List<DriveGroupRow>) {
    val privateCount get() = rows.count { it.profile == org.lemma.browser.agent.tabs.DriveTabProfile.PRIVATE }
    val personalCount get() = rows.size - privateCount
    val heading get() = "$task · ${rows.size} ${if (rows.size == 1) "tab" else "tabs"} · $privateCount Private · $personalCount Personal"

    /** The page picker keeps compact titles. Only the separate activity list expands the audit. */
    internal fun withHistory(log: DriveActivityLog) = copy(rows = rows.map { row ->
        row.copy(history = log.timeline(row.ref).joinToString("\n") { it.pageLine }.ifEmpty { null })
    })

    companion object {
        fun from(task: String, tabs: List<org.lemma.browser.agent.DriveTab>, activity: Map<String, String> = emptyMap()) =
            DriveGroupPresentation(task, tabs.mapIndexedNotNull { index, tab ->
                val identity = tab.identity ?: return@mapIndexedNotNull null
                DriveGroupRow(tab.id, tab.id.removePrefix("t").takeIf { it.all(Char::isDigit) && it.isNotEmpty() }
                    ?: (index + 1).toString(), identity.binding.profile, tab.selected, tab.loading,
                    identity.openerRef, activity[tab.id])
            })
    }
}

data class DriveEndFile(val name: String, val expiresAtMillis: Long) {
    fun remaining(now: Long): String? {
        if (expiresAtMillis <= now) return null
        val minutes = (expiresAtMillis - now - 1) / 60_000 + 1
        return if (minutes >= 60) "${minutes / 60} hours left" else "$minutes min left"
    }
}
