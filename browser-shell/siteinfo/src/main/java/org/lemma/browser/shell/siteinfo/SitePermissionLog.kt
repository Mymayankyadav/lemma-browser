// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.siteinfo

import android.app.Activity
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.LineRows
import org.lemma.browser.approvals.look.LineTypes
import org.lemma.browser.approvals.look.lineWords
import org.lemma.browser.shell.R
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.history.SiteRequest
import org.lemma.browser.shell.settings.AutoplayMode
import org.lemma.browser.shell.settings.BrowserPreferences
import org.lemma.browser.shell.settings.BrowserOrigin
import org.lemma.browser.shell.settings.PermissionState
import org.lemma.browser.shell.settings.SitePermission
import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** Native defaults and the second callback of a shared autoplay question are not fresh requests. */
internal fun logOwnerQuestion(state: PermissionState, reused: Boolean = false) =
    state == PermissionState.ASK && !reused

internal class SitePermissionLog(
    private val write: (SiteRequest) -> Unit,
    private val used: (SiteRequest, Long, Int) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    constructor(history: HistoryStore) : this(history::recordRequest, history::usedPermission)

    private val granted = mutableMapOf<SitePermission, SiteRequest>()
    private val active = mutableMapOf<SitePermission, Pair<SiteRequest, Long>>()

    fun record(site: BrowserOrigin, permission: SitePermission, answer: PermissionState) {
        val entry = SiteRequest(site.value, permission.name, clock(), answer.name, null, 0)
        if (answer == PermissionState.ON) granted[permission] = entry else granted.remove(permission)
        write(entry)
    }

    fun recording(site: BrowserOrigin, running: Set<SitePermission>) {
        val now = clock()
        for (permission in active.keys.toList()) if (permission !in running) stop(permission, now)
        for (permission in running) {
            if (permission in active) continue
            val entry = granted[permission]?.takeIf { it.site == site.value } ?: continue
            active[permission] = entry to now
            used(entry, now, 0)
        }
    }

    private fun stop(permission: SitePermission, now: Long) {
        val (entry, start) = active.remove(permission) ?: return
        granted.remove(permission, entry)
        used(entry, now, ((now - start).coerceAtLeast(0L) / 60_000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }

    fun finishPage() {
        val now = clock()
        for (permission in active.keys.toList()) stop(permission, now)
        granted.clear()
    }
}

/** Newest decision for each host and permission. Different origins retain separate decisions. */
internal fun recentActivity(requests: List<SiteRequest>) =
    requests.sortedByDescending { it.askedAt }.distinctBy { it.site to it.permission }

internal fun permissionDetail(activity: Activity, entry: SiteRequest, now: Instant, zone: ZoneId): String {
    val today = now.atZone(zone).toLocalDate()
    val at = Instant.ofEpochMilli(entry.lastUsedAt ?: entry.askedAt).atZone(zone)
    val day = at.toLocalDate()
    val month = at.month.getDisplayName(TextStyle.FULL, Locale.getDefault())
    return with(activity) {
        when {
            entry.lastUsedAt != null -> {
                val date = when (day) {
                    today -> getString(R.string.library_today).lowercase(Locale.getDefault())
                    today.minusDays(1) -> getString(R.string.library_yesterday).lowercase(Locale.getDefault())
                    else -> java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).format(day)
                }
                if (entry.minutes > 0) getString(R.string.line_site_used_for, date, entry.minutes)
                else getString(R.string.line_site_used, date)
            }
            entry.answer == PermissionState.OFF.name -> getString(R.string.line_site_said_no)
            day == today && at.hour < 12 -> getString(R.string.line_site_morning)
            else -> getString(R.string.line_site_asked, month)
        }
    }
}

internal fun showPermissionActivity(
    activity: Activity, body: LinearLayout, selected: SitePermission,
    owner: GeckoSiteInformation?, history: HistoryStore = HistoryStore.personal(activity),
    complete: (Boolean) -> Unit,
) {
    val section = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    body.addView(section)
    fun current() = section.parent === body && section.isAttachedToWindow && body.isAttachedToWindow
    if (owner != null) {
        var saving = false
        body.addView(LineRows.row(activity, activity.getString(R.string.line_site_revoke_all),
            activity.getString(R.string.line_site_ask_again), onTap = {
                if (!saving && current() && body.hasWindowFocus()) {
                    saving = true
                    owner.takeBackAll { success ->
                        saving = false
                        if (current()) complete(success)
                    }
                }
            }))
    }
    fun render(response: Result<List<SiteRequest>>) {
        if (!current()) return
        val latest = response.getOrNull() ?: return
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        val recent = latest.mapNotNull { request ->
            val permission = SitePermission.entries.find { it.name == request.permission } ?: return@mapNotNull null
            val site = BrowserOrigin.parse(request.site) ?: return@mapNotNull null
            Triple(request, permission, site)
        }.sortedByDescending { it.second == selected }
        if (recent.isNotEmpty()) {
            section.addView(activity.lineWords(activity.getString(R.string.line_site_lately), LineTypes.section))
            for ((request, permission, site) in recent) {
                val kind = activity.getString(if (permission == SitePermission.NOTIFICATIONS) R.string.line_notice_while_open else permission.label)
                val name = activity.getString(R.string.line_site_and_permission, site.host, kind)
                val detail = permissionDetail(activity, request, now, zone)
                section.addView(LineRows.row(activity, name, detail, style = LineRows.Style.LIST,
                    face = LineRows.letter(activity, site.host)))
            }
        }
    }
    // Settings builds the first section before showing the sheet. A fast history callback can
    // beat the first window traversal. Queue the read on this section's own attachment.
    section.post {
        if (current()) history.query({ recentActivity(recentRequests()) }, ::render)
    }
}

/** Clear only grants. A pre-existing refusal must never become an allow through inheritance. */
internal fun takeBackSiteRights(preferences: BrowserPreferences) {
    for (permission in SitePermission.entries) {
        val default = BrowserPreferences.permissionDefault(permission)
        if (permission != SitePermission.JAVASCRIPT) {
            preferences.update(default) { if (it == PermissionState.ON) PermissionState.ASK else it }
        }
        val exceptions = BrowserPreferences.permissionExceptions(permission)
        preferences.update(exceptions) { states ->
            states.entries.filterValues { it == PermissionState.ON }.keys.fold(states) { remaining, origin ->
                remaining.remove(origin)
            }
        }
    }
    // The global autoplay control has no Ask mode. Never promote a blocked stream.
    preferences.set(BrowserPreferences.Autoplay, AutoplayMode.BLOCK_ALL)
}
