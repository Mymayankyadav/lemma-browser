// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import org.lemma.browser.agent.DriveBrowser
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.httpsDriveOrigin
import org.lemma.browser.agent.tabs.DriveTabBinding
import java.util.Collections

/** Owner-device signing inputs only. Nothing here authorizes a page read or command. */
class TaskTabState internal constructor(
    val current: DriveTabBinding,
    val origin: String,
    live: List<DriveTabBinding>,
) {
    val live: List<DriveTabBinding> = Collections.unmodifiableList(ArrayList(live))
}

internal fun currentTaskTabState(
    browser: DriveBrowser?,
    closed: Boolean,
    active: Boolean,
    mode: DriveMode,
    readContext: () -> StepContext?,
): TaskTabState? {
    if (browser == null || closed || !active || !browser.requiresTabBinding) return null
    // An active task can be paused for the Owner to select a different tab or review a grant.
    if (mode == DriveMode.STOPPED) return null
    val current = browser.currentTabBinding() ?: return null
    val context = readContext() ?: return null
    if (context.tabId != current.tabRef || browser.currentTabBinding() != current) return null
    val origin = context.page.httpsDriveOrigin()?.value ?: return null
    val tabs = browser.tabs()
    val selected = tabs.singleOrNull { it.selected } ?: return null
    if (selected.loading || selected.identity?.binding != current) return null
    val live = tabs.map { tab ->
        tab.identity?.binding?.takeIf { it.tabRef == tab.id } ?: return null
    }
    if (live.distinctBy { it.tabRef }.size != live.size) return null
    return TaskTabState(current, origin, live)
}
