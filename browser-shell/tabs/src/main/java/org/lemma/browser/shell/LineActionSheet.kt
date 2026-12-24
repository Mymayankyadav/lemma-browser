// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.app.Activity
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.LineButtons
import org.lemma.browser.approvals.look.LineEdge
import org.lemma.browser.approvals.look.LineFill
import org.lemma.browser.approvals.look.LineRows
import org.lemma.browser.approvals.look.LineSheet
import org.lemma.browser.approvals.look.LineTypes
import org.lemma.browser.approvals.look.LineWords
import org.lemma.browser.approvals.look.lineBox
import org.lemma.browser.approvals.look.lineDp
import org.lemma.browser.approvals.look.lineIcon
import org.lemma.browser.approvals.look.lineLarge
import org.lemma.browser.approvals.look.lineShape
import org.lemma.browser.approvals.look.lineWords
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.profiles.TabProfileKind

/** Layout only. Decisions still run through the owner's page stamp and live registry. */
internal class LineActionSheet(
    private val activity: Activity, secure: Boolean, private val header: MenuHeader, dismissed: () -> Unit,
) {
    private val page = header.title == R.string.browser_menu_title
    private val content = LinearLayout(activity).apply {
        id = R.id.browser_menu_sheet
        orientation = LinearLayout.VERTICAL
    }
    private val title = when (header.title) {
        R.string.browser_menu_title -> activity.getString(R.string.line_menu_title)
        R.string.browser_link_menu -> header.detail?.takeIf { it.isNotBlank() }?.let(::menuDisplayText)
            ?: activity.getString(header.title)
        R.string.browser_image_menu -> activity.getString(R.string.line_picture)
        else -> activity.getString(header.title)
    }
    private val sheet = LineSheet(activity, title, content,
        if (header.title == R.string.browser_link_menu) null else header.detail?.let(::menuDisplayText)).apply {
        if (secure) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setOnDismissListener { dismissed() }
    }
    private var saved: Boolean? = null
    private var refreshBookmark: (() -> Unit)? = null
    private var decided = false
    private var imageMetadata: android.widget.TextView? = null

    fun fileSize(bytes: Long?) {
        val view = imageMetadata ?: return
        val host = header.url?.let(::webAddress)?.host
        val size = bytes?.takeIf { it >= 0 }?.let { android.text.format.Formatter.formatShortFileSize(activity, it) }
        view.text = when {
            host != null && size != null -> activity.getString(R.string.line_file_with_size, host, size)
            else -> host ?: size.orEmpty()
        }
        view.visibility = if (view.text.isEmpty()) View.GONE else View.VISIBLE
    }

    fun show() = sheet.show()
    fun dismiss() { decided = true; sheet.dismiss() }
    fun bookmarked(value: Boolean) { saved = value; refreshBookmark?.invoke() }

    fun bind(actions: List<MenuAction>, forward: Boolean, loading: Boolean, following: Boolean, site: String?,
        clicked: (MenuAction) -> Unit,
    ) {
        fun choose(action: MenuAction) {
            if (!decided) clicked(action)
        }
        if (!page) {
            if (header.title == R.string.browser_image_menu) {
                imageMetadata = activity.lineWords("", LineTypes.second, LineWords.quiet).also(content::addView)
                fileSize(null)
            } else header.url?.let { content.addView(activity.lineWords(menuDisplayText(it), LineTypes.second, LineWords.quiet)) }
            addContext(actions, ::choose)
            return
        }
        val byId = actions.associateBy(MenuAction::id)
        val offered = LineMenu.rows(byId.keys)
        fun render(more: Boolean) {
            content.removeAllViews()
            refreshBookmark = null
            sheet.replaceTitle(if (more) activity.getString(R.string.line_menu_more_tools) else title)
            if (!more) {
                val buttons = offered.filter { it.section == LineMenu.Section.BUTTON }
                buttons.chunked(if (activity.lineLarge) 2 else 4).forEach { group ->
                    horizontal(group, 8) { item ->
                        val owner = byId.getValue(item.id)
                        val star = item.id == MenuIds.Bookmark
                        val stop = item.id == MenuIds.Reload && loading
                        val box = LinearLayout(activity)
                        fun show() {
                            box.removeAllViews()
                            val enabled = when (item.id) {
                                MenuIds.Forward -> forward
                                MenuIds.Bookmark -> saved != null
                                else -> true
                            }
                            val label = when {
                                stop -> R.string.line_menu_stop
                                star && saved == true -> R.string.line_menu_starred
                                else -> item.label
                            }
                            val sign = if (stop) Signs.drawable.line_icon_stop else item.icon
                            box.addView(LineButtons.tile(activity, activity.getString(label), sign) {
                                if (enabled) choose(owner)
                            }.apply {
                                isEnabled = enabled
                                isSelected = star && saved == true
                                if (!enabled) alpha = .45f
                            }, MATCH_PARENT, MATCH_PARENT)
                        }
                        if (star) refreshBookmark = ::show
                        show()
                        box
                    }
                }
                offered.filter { it.section == LineMenu.Section.NEW }
                    .chunked(if (activity.lineLarge) 1 else 2).forEach { group ->
                        horizontal(group, 10) { item ->
                            val action = byId.getValue(item.id)
                            newPageButton(action) { choose(action) }
                        }
                    }
            }
            val section = if (more) LineMenu.Section.MORE else LineMenu.Section.ROW
            val rows = offered.filter { it.section == section }.map { item ->
                val label = if (item.id == MenuIds.Follow && following) R.string.line_menu_stop_following else item.label
                val about = item.id == MenuIds.SiteInformation
                val icon = if (about && site != activity.getString(R.string.browser_connection_secure))
                    Signs.drawable.line_icon_info else item.icon
                val next = if (item.id == MenuIds.MoreTools) activity.lineIcon(Signs.drawable.line_icon_next, 22) else null
                LineRows.row(activity, activity.getString(label), if (about) site else null, icon,
                    if (more) LineRows.Style.SECOND else LineRows.Style.SHEET, end = next) {
                    if (next != null) render(true) else choose(byId.getValue(item.id))
                }
            }
            if (more) rows.forEach { content.addView(it) } else content.addView(LineRows.list(activity, rows))
            sheet.setOnKeyListener { _, key, event ->
                if (more && key == KeyEvent.KEYCODE_BACK) {
                    if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) render(false)
                    true
                } else false
            }
        }
        render(false)
    }

    private fun horizontal(items: List<LineMenu.Item>, gap: Int, build: (LineMenu.Item) -> View) {
        val row = LinearLayout(activity).apply { isBaselineAligned = false }
        items.forEachIndexed { index, item ->
            row.addView(build(item), LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply {
                if (index > 0) marginStart = activity.lineDp(gap)
            })
        }
        content.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = activity.lineDp(8) })
    }

    private fun newPageButton(action: MenuAction, tap: () -> Unit): View {
        val private = action.destination == TabProfileKind.PRIVATE ||
            action.destination == null && action.id == MenuIds.NewPrivateTab
        val personal = action.destination == TabProfileKind.PERSONAL
        val label = activity.getString(when {
            private -> R.string.line_menu_new_private_tab
            personal -> R.string.line_menu_personal
            else -> R.string.line_menu_new_tab
        })
        val tint = if (private) LineWords.violetWords else LineWords.words
        return LinearLayout(activity).apply {
            lineBox(label)
            minimumHeight = activity.lineDp(50)
            gravity = Gravity.CENTER
            background = activity.lineShape(if (private) LineFill.violetPale else null, 25,
                if (private) LineEdge.violetEdge else LineEdge.outline)
            addView(activity.lineIcon(if (private) Signs.drawable.line_icon_eyeoff else Signs.drawable.line_icon_plus, 22, tint))
            addView(activity.lineWords(label, LineTypes.smallButton, tint).apply { setPadding(activity.lineDp(6), 0, 0, 0) })
            setOnClickListener { tap() }
        }
    }

    private fun addContext(actions: List<MenuAction>, choose: (MenuAction) -> Unit) {
        val label = linkedMapOf(
            MenuIds.OpenLinkNewTab to R.string.line_new_page,
            MenuIds.OpenHere to R.string.line_open_here,
            MenuIds.OpenLinkPrivateTab to R.string.line_as_private,
            MenuIds.OpenLinkPersonalTab to R.string.line_as_personal,
            MenuIds.OpenLinkInMiniBrowser to R.string.line_look_here,
            MenuIds.AskAboutLink to R.string.line_ask_link,
            MenuIds.AddToReadingList to R.string.line_read_later,
            MenuIds.AskAboutImage to R.string.line_ask_image,
            MenuIds.OpenImageNewTab to R.string.line_new_page,
            MenuIds.DownloadImage to R.string.line_save_it,
            MenuIds.CopyImage to R.string.line_copy_it,
            MenuIds.ShareImage to R.string.line_share_it,
            MenuIds.FindImageSource to R.string.line_picture_source,
            MenuIds.AskAboutMoment to R.string.line_ask_moment,
            MenuIds.MediaSaveMoment to R.string.line_keep_moment,
            MenuIds.MediaPictureInPicture to R.string.line_in_corner,
            MenuIds.MediaSaveOptions to R.string.line_media_save,
            MenuIds.MediaShowControls to R.string.line_playing_now,
            MenuIds.MediaFullscreen to R.string.line_media_full,
        )
        val tiles = linkedMapOf(MenuIds.CopyLink to R.string.line_context_copy, MenuIds.ShareLink to R.string.line_share,
            MenuIds.DownloadLink to R.string.line_save)
        val byId = actions.associateBy(MenuAction::id)
        val rows = (label.keys + byId.keys).filterNot { it in tiles }.mapNotNull { id ->
            val action = byId[id] ?: return@mapNotNull null
            val words = label[id]?.let(activity::getString) ?: action.label
            val detail = if (id == MenuIds.OpenLinkInMiniBrowser) activity.getString(R.string.line_small_window) else null
            val badge = if (id == MenuIds.OpenLinkNewTab && action.destination != null) {
                val private = action.destination == TabProfileKind.PRIVATE
                activity.lineWords(activity.getString(if (private) R.string.line_label_private else R.string.line_label_personal),
                    LineTypes.second, if (private) LineWords.violetWords else LineWords.words).apply {
                    background = activity.lineShape(if (private) LineFill.violetPale else LineFill.tint, 15)
                    val side = activity.lineDp(10)
                    setPadding(side, activity.lineDp(4), side, activity.lineDp(4))
                }
            } else null
            LineRows.row(activity, words, detail, contextIcon(id), end = badge) { choose(action) }
        }
        content.addView(LineRows.list(activity, rows))
        val bottom = tiles.keys.mapNotNull { id ->
            if (id !in byId) null else LineMenu.Item(id, LineMenu.Section.BUTTON, tiles.getValue(id), contextIcon(id))
        }
        bottom.chunked(if (activity.lineLarge) 1 else 3).forEach { group ->
            horizontal(group, 8) { item ->
                LineButtons.tile(activity, activity.getString(item.label), item.icon) { choose(byId.getValue(item.id)) }
            }
        }
    }

    private fun contextIcon(id: String): Int = when (id) {
        MenuIds.OpenHere -> Signs.drawable.line_icon_folder
        MenuIds.MediaShowControls -> Signs.drawable.line_icon_sound
        MenuIds.MediaFullscreen -> Signs.drawable.line_icon_expand
        MenuIds.OpenLinkNewTab, MenuIds.OpenImageNewTab -> Signs.drawable.line_icon_plus
        MenuIds.OpenLinkPrivateTab -> Signs.drawable.line_icon_eyeoff
        MenuIds.OpenLinkPersonalTab -> Signs.drawable.line_icon_user
        MenuIds.OpenLinkInGroup -> Signs.drawable.line_icon_folder
        MenuIds.MediaPictureInPicture, MenuIds.OpenLinkInMiniBrowser -> Signs.drawable.line_icon_mini
        MenuIds.SaveToLemma, MenuIds.MediaSaveMoment -> Signs.drawable.line_icon_pencil
        MenuIds.ShareImage, MenuIds.ShareLink -> Signs.drawable.line_icon_share
        MenuIds.MediaSaveOptions, MenuIds.DownloadLink, MenuIds.DownloadImage -> Signs.drawable.line_icon_down2
        MenuIds.CopyLink, MenuIds.CopyLinkText, MenuIds.CopyImage, MenuIds.MediaCopyAddress -> Signs.drawable.line_icon_copy
        MenuIds.AskAboutLink, MenuIds.AskAboutImage, MenuIds.AskAboutMoment -> Signs.drawable.line_icon_chat
        MenuIds.SearchImage, MenuIds.FindImageSource -> Signs.drawable.line_icon_search
        MenuIds.AddToReadingList -> Signs.drawable.line_icon_book
        else -> Signs.drawable.line_icon_info
    }
}
