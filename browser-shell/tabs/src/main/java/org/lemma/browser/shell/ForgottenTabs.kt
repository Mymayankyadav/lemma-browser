// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.time.Instant
import java.time.ZoneId

internal data class ForgottenTabsState(
    val ids: List<String> = emptyList(),
    val forgottenSince: Long? = null,
    val putAwayAt: Long? = null,
    val dueIds: List<String> = emptyList(),
)

/** Pure reminder policy. Only the foreground Personal UI may remember or apply this result. */
internal object ForgottenTabs {
    fun evaluate(
        tabs: List<ManualTab>,
        privateMode: Boolean,
        nowMillis: Long,
        inactiveDays: Int? = 21,
        forgottenSince: Long? = null,
        soundingIds: Set<String> = emptySet(),
        taskIds: Set<String> = emptySet(),
        excludedIds: Set<String> = emptySet(),
        rowShown: Boolean = false,
        zone: ZoneId = ZoneId.systemDefault(),
    ): ForgottenTabsState {
        if (privateMode || inactiveDays !in setOf(7, 14, 21, 30)) return ForgottenTabsState()
        val cutoff = nowMillis - inactiveDays!! * DAY_MILLIS
        val ids = tabs.filter {
            !it.pinned && it.id !in soundingIds && it.id !in taskIds && it.id !in excludedIds &&
                it.lastTouchedAt <= cutoff
        }.map(ManualTab::id)
        if (ids.isEmpty()) return ForgottenTabsState()
        val since = forgottenSince ?: nowMillis.takeIf { rowShown }
        val due = since?.let { Instant.ofEpochMilli(it).atZone(zone).plusDays(14).toInstant().toEpochMilli() }
        return ForgottenTabsState(ids, since, due, ids.takeIf { due != null && nowMillis >= due }.orEmpty())
    }
}
