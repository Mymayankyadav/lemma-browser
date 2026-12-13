// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12Palette
import org.lemma.browser.shell.chrome.V12Row
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12GroupHeading
import org.lemma.browser.shell.chrome.v12Hairline
import org.lemma.browser.shell.chrome.v12Px
import org.lemma.browser.shell.chrome.v12Text

/**
 * B43 (frames native-toolbar-ipad, native-personal-tabs-ipad, native-history-ipad and the other tablet browser frames):
 * on a wide screen the browser sits beside the app's rail (Today, Study, Calendar, Life, Progress) and a library
 * sidebar (Library, Assistant, Back to workspace). Only the v12 look draws it; every row runs the menu action of the
 * same name, so the sidebar offers nothing the browser menu does not.
 */
internal class V12TabletSidebar(
    context: Context,
    private val palette: V12Palette = V12Tokens.palette(context),
    private val destination: (String) -> Unit,
    private val perform: (String) -> Unit,
) : LinearLayout(context) {
    private val library = LinearLayout(context).apply { orientation = VERTICAL }

    init {
        orientation = HORIZONTAL
        setBackgroundColor(palette.page)
        addView(rail(), LayoutParams(context.v12Px(RAIL_WIDTH), MATCH_PARENT))
        addView(v12Divider(), LayoutParams(maxOf(1, context.v12Px(1)), MATCH_PARENT))
        addView(ScrollView(context).apply { addView(library) }, LayoutParams(context.v12Px(LIBRARY_WIDTH), MATCH_PARENT))
        addView(v12Divider(), LayoutParams(maxOf(1, context.v12Px(1)), MATCH_PARENT))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    private fun v12Divider() = View(context).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setBackgroundColor(palette.hairline)
    }

    private fun rail() = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(0, context.v12Px(12), 0, context.v12Px(12))
        RAIL.forEach { (id, icon, label) ->
            val current = id == CURRENT
            addView(object : TextView(context) {
                override fun getAccessibilityClassName(): CharSequence = android.widget.Button::class.java.name
            }.apply {
                text = context.getString(label)
                v12Text(if (current) palette.accentInk else palette.muted, 11f, if (current) 600 else 500)
                gravity = Gravity.CENTER_HORIZONTAL
                compoundDrawablePadding = context.v12Px(2)
                setCompoundDrawablesWithIntrinsicBounds(
                    null,
                    org.lemma.browser.shell.chrome.V12IconDrawable(context, icon, if (current) palette.accentInk else palette.muted, context.v12Px(22)),
                    null, null,
                )
                setPadding(0, context.v12Px(8), 0, context.v12Px(8))
                minHeight = context.v12Px(V12Sheet.SLOT + 12)
                background = if (current) GradientDrawable().apply {
                    setColor(palette.accentSoft)
                    cornerRadius = context.v12Px(12).toFloat()
                } else null
                isSelected = current
                isFocusable = true
                isClickable = true
                setOnClickListener { destination(id) }
            }, LayoutParams(context.v12Px(RAIL_WIDTH - 12), WRAP_CONTENT).apply { bottomMargin = context.v12Px(4) })
        }
    }

    /** The rows the browser menu offers for this page, in the frame's order; a row the menu hides is not drawn. */
    fun setActions(actions: List<MenuAction>) {
        library.removeAllViews()
        val byId = actions.associateBy(MenuAction::id)
        fun section(title: Int, rows: List<Pair<String, V12Icon>>) {
            val present = rows.filter { (id, _) -> id in byId }
            if (present.isEmpty()) return
            library.addView(v12GroupHeading(context, palette, context.getString(title)))
            present.forEach { (id, icon) -> library.addView(row(byId.getValue(id).label, icon) { perform(id) }) }
        }
        section(R.string.b43_sidebar_library, listOf(
            MenuIds.Bookmarks to V12Icon.STAR, MenuIds.History to V12Icon.HISTORY, MenuIds.Downloads to V12Icon.DOWNLOAD,
        ))
        section(R.string.b43_sidebar_assistant, listOf(
            MenuIds.PinnedAnswers to V12Icon.BOOKMARK, MenuIds.BrowsingMemories to V12Icon.LAYERS,
            MenuIds.DriveTasks to V12Icon.SMARTPHONE,
        ))
        library.addView(View(context), LayoutParams(0, context.v12Px(12)))
        library.addView(v12Hairline(context, palette))
        byId[MenuIds.BackToWorkspace]?.let { library.addView(row(it.label, V12Icon.EXTERNAL) { perform(MenuIds.BackToWorkspace) }) }
    }

    private fun row(label: String, icon: V12Icon, click: () -> Unit) =
        V12Row(context, palette, icon, label, height = V12Sheet.SLOT).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { click() }
        }

    companion object {
        const val RAIL_WIDTH = 72
        const val LIBRARY_WIDTH = 216
        const val CURRENT = "life"

        /** Today, Study, Calendar, Life, Progress: the app's v12 navigation, in its order. */
        val RAIL = listOf(
            Triple("today", V12Icon.TODAY, R.string.b43_rail_today),
            Triple("study", V12Icon.STUDY, R.string.b43_rail_study),
            Triple("calendar", V12Icon.CALENDAR, R.string.b43_rail_calendar),
            Triple("life", V12Icon.LIFE, R.string.b43_rail_life),
            Triple("progress", V12Icon.PROGRESS, R.string.b43_rail_progress),
        )
    }
}
