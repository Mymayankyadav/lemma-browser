// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import android.app.Activity
import android.graphics.Bitmap
import android.view.View
import android.widget.FrameLayout
import org.lemma.browser.shell.tabs.MiniPersonalTab
import org.lemma.browser.shell.tabs.TabSessionKind
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.MediaSession

/** Host callbacks run on the UI thread. The host owns its Personal tab list and workspace frame. */
interface MiniBrowserHost {
    fun openInFull(tab: MiniPersonalTab<GeckoSession>)

    /** Routes to the full Strict Private host. The address never enters the Personal tab store. */
    fun openPrivateLink(address: String)

    /** Creates and registers an ordinary Personal tab with the established browser runtime. */
    fun createPersonalTab(address: String): MiniPersonalTab<GeckoSession>? = null

    fun onMiniLayoutChanged(layout: MiniLayoutRequest) {}
    fun onMiniPageChanged(tabId: String?, page: MiniTabPresentation?) {}
    fun onMiniTabEvicted(tab: MiniPersonalTab<GeckoSession>) {}
    fun onMiniPictureInPictureChanged(inPictureInPicture: Boolean) {}
    fun focusWorkspace() {}

    fun presentationFor(tab: MiniPersonalTab<GeckoSession>): MiniTabPresentation = MiniTabPresentation()
    fun playbackFor(tab: MiniPersonalTab<GeckoSession>): MiniTabPlayback = MiniTabPlayback()

    /** When registered by the Tutor workspace, Ask can also focus its composer. */
    val askTutor: (() -> Unit)? get() = null
    /** Receives the draft accepted by B28's typed Ask action. */
    val askFromOmnibox: ((String) -> Unit)? get() = null
    val openFullDrive: ((HandOffToFullDrive) -> Unit)? get() = null
    fun driveTaskFor(tab: MiniPersonalTab<GeckoSession>): String? = null

    /** A35 · the host's rows for this tab. The kit calls it on the UI thread just before it shows its menu, while the
     *  page still has its selection, in either look. An empty list adds nothing. */
    fun miniMenuRows(tab: MiniPersonalTab<GeckoSession>): List<MiniHostRow> = emptyList()
    /** A35 · the kit's menu opened (true) or closed (false), however it closed. */
    fun onMiniMenuShown(shown: Boolean) {}
}

/** A35 · a row the host adds at the end of the mini menu, under a divider. */
data class MiniHostRow(val label: CharSequence, val enabled: Boolean = true, val run: () -> Unit)

data class MiniTabPresentation(
    val title: String = "",
    val address: String = "",
    val favicon: Bitmap? = null,
    val loading: Boolean = false,
    val progress: Int = 0,
    val canGoBack: Boolean? = null,
)

/** Playback already active in the full tab before it transfers into the mini view. */
data class MiniTabPlayback(
    val media: MediaSession? = null,
    val state: MiniPlaybackState = MiniPlaybackState(),
)

sealed interface MiniLinkResult {
    data class Personal(val tabId: String) : MiniLinkResult
    data object Private : MiniLinkResult
    data class Refused(val kind: TabSessionKind) : MiniLinkResult
    data object InvalidAddress : MiniLinkResult
    data object Unavailable : MiniLinkResult
}

data class MiniOmniboxRequest(
    val tabId: String,
    val address: String,
    val navigate: (String) -> Boolean,
    val selectTab: (String) -> Boolean,
    val dismiss: () -> Unit,
    val ask: (() -> Unit)?,
)

/** Mounts the shared omnibox in the supplied window-width container. Close releases its IME and listeners. */
fun interface MiniOmnibox {
    fun open(activity: Activity, parent: FrameLayout, request: MiniOmniboxRequest): AutoCloseable
}

data class MiniCompanionRequest(
    val tab: MiniPersonalTab<GeckoSession>,
    val page: MiniTabPresentation,
    val pageView: GeckoView,
    val close: () -> Unit,
)

/** Mounts the Companion surface for the selected Personal tab. */
fun interface MiniCompanion {
    fun create(activity: Activity, request: MiniCompanionRequest): View
}

internal data class SidePage(val page: MiniTabPresentation, val forward: Boolean, val failed: Boolean)
internal enum class SideAction { EDIT, BACK, FORWARD, RELOAD, MENU, SHARE }
