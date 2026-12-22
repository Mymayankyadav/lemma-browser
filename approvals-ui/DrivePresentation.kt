// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import org.lemma.browser.agent.DriveAudit
import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DriveKey
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.approval.b48ActionLabel

internal enum class DriveBandAction { TAKE_OVER, GIVE_BACK }

internal data class DriveBandPresentation(
    val title: String,
    val detail: String,
    val amber: Boolean = false,
    val action: DriveBandAction? = null,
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

/** Starts once per owner handoff. The caller uses the runner's existing pause command on expiry. */
internal class YourTurnTimeout {
    private var waiting = false
    private var deadline: Long? = null

    fun update(waiting: Boolean, now: Long) {
        if (this.waiting == waiting) return
        this.waiting = waiting
        deadline = if (waiting) now + 600_000L else null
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

    val detail: String get() = listOfNotNull(origin, when (outcome) {
        StepOutcome.APPLIED, StepOutcome.FILLED -> null
        StepOutcome.BLOCKED -> "Blocked"
        StepOutcome.PAUSED -> "Paused"
        StepOutcome.YOUR_TURN -> "Your turn"
        StepOutcome.FAILED -> "Failed"
        StepOutcome.DECLINED -> "Declined"
        StepOutcome.EXPIRED -> "Expired"
    }).joinToString(" · ")
}

/** Mirrors the host's What Claude saw audit for the current Drive session. Use on the Drive UI thread. */
class DriveActivityLog(private val audit: DriveAudit) : DriveAudit {
    private val entries = mutableListOf<DriveActivityEntry>()
    private val listeners = mutableSetOf<() -> Unit>()
    private var opened = 0
    private var read = 0
    private var typed = 0

    internal val steps: List<DriveActivityEntry> get() = entries.toList()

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
        entries += DriveActivityEntry(event.kind, event.origin, event.outcome, key)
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
data class DriveGroupRow(
    val ref: String, val number: String, val profile: org.lemma.browser.agent.tabs.DriveTabProfile,
    val selected: Boolean, val loading: Boolean, val opener: String?, val activity: String?,
) {
    val badge: String get() = "${if (profile == org.lemma.browser.agent.tabs.DriveTabProfile.PRIVATE) "Private" else "Personal"} $number"
    val preview: String get() = if (profile == org.lemma.browser.agent.tabs.DriveTabProfile.PRIVATE) "Preview hidden" else ""
    val state: String get() = listOfNotNull(if (selected) "Selected" else null,
        activity?.takeIf { it.isNotBlank() } ?: if (loading) "Loading" else "Ready").joinToString(" · ")

    /** The words of the tab's tile and of its row in Drive activity, with the page [title] after the number when there is one. */
    fun tileWords(title: String? = null) = words(badge, plainTitle(title), preview, state)
    fun activityWords(title: String? = null) = words(badge, plainTitle(title), state)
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
