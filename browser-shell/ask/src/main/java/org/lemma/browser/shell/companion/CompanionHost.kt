// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.net.Uri
import org.lemma.browser.agent.watch.WatchAudit
import org.lemma.browser.agent.watch.WatchPolicy

enum class CompanionFilePicker { PHOTO, PDF }

/** A host-owned action; the host keeps its existing consent and approval gates. */
data class CompanionTask(val id: String, val label: String, val run: () -> Unit)

/** Native surfaces controlled by the embedding app, outside the browser's own sheet and pickers. */
data class CompanionProtectedSurfaces(
    val sheetOpen: Boolean = false,
    val approvalWaiting: Boolean = false,
    val paymentHandover: Boolean = false,
)

/** Owner settings and native host actions for a personal browser surface. */
class CompanionHost @JvmOverloads constructor(
    val transport: CompanionTransport? = null,
    val contextDefault: () -> CompanionDefault = { CompanionDefault.NOTHING },
    val groupForTab: ((String) -> String)? = null,
    val personalTabs: (() -> List<CompanionTab>)? = null,
    val selectPersonalTab: ((String) -> Boolean)? = null,
    val askOffForSite: (String) -> Boolean = { false },
    val pickFile: ((CompanionFilePicker, (Uri?) -> Unit) -> Unit)? = null,
    val openChat: (String) -> Boolean = { false },
    val showOnPage: ((CompanionTab, CompanionReference) -> Boolean)? = null,
    val makeCard: ((CompanionTab, String) -> Unit)? = null,
    val saveToNotes: ((CompanionTab, String) -> Unit)? = null,
    val protectedSurfaces: () -> CompanionProtectedSurfaces = { CompanionProtectedSurfaces() },
    val watchPolicy: WatchPolicy = WatchPolicy { _, _ -> false },
    val watchAudit: WatchAudit? = null,
    val askClaudeTo: (() -> List<CompanionTask>)? = null,
    /** Both callbacks must be supplied together for host-owned tabs. Seek is absolute seconds. */
    val canSeekPersonalTab: ((CompanionTab, Double) -> Boolean)? = null,
    val seekPersonalTab: ((CompanionTab, Double) -> Boolean)? = null,
    /** Reopen in the original group, selecting the reopened tab. */
    val canReopenPersonalTab: ((CompanionTab) -> Boolean)? = null,
    val reopenPersonalTab: ((CompanionTab) -> Boolean)? = null,
    /** B50: absent or disabled by default; the embedding host owns task authority and Stop. */
    val driveTasks: org.lemma.browser.shell.companion.drive.DriveTaskCompanionHost? = null,
)
