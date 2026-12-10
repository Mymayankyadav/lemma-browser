// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

/** A registered native or host settings destination, with its current value for display and search. */
class BrowserSettingsLink(val currentValue: () -> String, val open: () -> Unit)

enum class TabSetting { GROUPS, INACTIVE, CLOSE_AFTER, PRIVATE_LOCK }

sealed interface SafeBrowsingStatus {
    data class Available(val provider: String) : SafeBrowsingStatus
    data class Unavailable(val reason: String) : SafeBrowsingStatus
}

interface SiteSettingsBinding {
    fun existingExceptions(permission: SitePermission, onResult: (Map<BrowserOrigin, PermissionState>) -> Unit)

    /** A null state clears this personal exception. Success returns the engine's exact Undo operation. */
    fun setExistingException(
        permission: SitePermission,
        origin: BrowserOrigin,
        state: PermissionState?,
        onResult: (undo: (() -> Unit)?) -> Unit,
    )
}

class DownloadsSettings(
    val chooseLocation: ((onChosen: (String) -> Unit) -> Unit)? = null,
    val locationLabel: (String) -> String = { it },
    val askWhereToSaveAvailable: Boolean = false,
    val pdfViewers: Set<PdfViewer> = emptySet(),
)

class ReaderSettings(val suggestionAvailable: Boolean = true)

class TranslationSettings(val downloadedModels: BrowserSettingsLink)

/** Hosts register only behavior they implement. The preference catalog is shared even if a host omits a row. */
data class BrowserSettingsHost(
    val toolbarShortcuts: Set<ToolbarShortcut> = emptySet(),
    val newTabShortcutsAvailable: Boolean = false,
    val linkTargets: Set<LemmaLinkTarget> = emptySet(),
    val tabSettings: Set<TabSetting> = emptySet(),
    val safeBrowsing: SafeBrowsingStatus? = null,
    val siteSettings: SiteSettingsBinding? = null,
    val deleteBrowsingData: BrowserSettingsLink? = null,
    val deleteDataOnExitAvailable: Boolean = false,
    val downloads: DownloadsSettings? = null,
    val reader: ReaderSettings? = null,
    val translations: TranslationSettings? = null,
    val qrCodes: BrowserSettingsLink? = null,
    val defaultChatChoices: Set<AskChat> = emptySet(),
    val askSharingAvailable: Boolean = false,
    val askScreenshotsAvailable: Boolean = false,
    val watchFilters: BrowserSettingsLink? = null,
    val browserSafety: BrowserSettingsLink? = null,
    val siteAccess: BrowserSettingsLink? = null,
    val mediaSaveRules: BrowserSettingsLink? = null,
    val backgroundPlayAvailable: Boolean = false,
    val pictureInPictureAvailable: Boolean = false,
    val privateMode: Boolean = false,
)
