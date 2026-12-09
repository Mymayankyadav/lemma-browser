// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.net.Uri

enum class CompanionFilePicker { PHOTO, PDF }

/** Owner settings and native host actions for a personal browser surface. */
class CompanionHost(
    val transport: CompanionTransport? = null,
    val contextDefault: () -> CompanionDefault = { CompanionDefault.NOTHING },
    val groupForTab: (String) -> String = { "ungrouped" },
    val personalTabs: (() -> List<CompanionTab>)? = null,
    val selectPersonalTab: ((String) -> Boolean)? = null,
    val askOffForSite: (String) -> Boolean = { false },
    val pickFile: ((CompanionFilePicker, (Uri?) -> Unit) -> Unit)? = null,
    val openChat: (String) -> Boolean = { false },
    val showOnPage: ((CompanionTab, CompanionReference) -> Boolean)? = null,
    val makeCard: ((CompanionTab, String) -> Unit)? = null,
    val saveToNotes: ((CompanionTab, String) -> Unit)? = null,
)
