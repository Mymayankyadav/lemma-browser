// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12IconDrawable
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
    /** B44 (#89): true in the Private space, so the switch shows it current. */
    private val privateMode: Boolean = false,
    /** Whether the Private space can be opened; the Private half is disabled when it cannot. */
    private val privateAvailable: Boolean = true,
    /** The tab switcher's own Personal/Private action. */
    private val switchSpace: () -> Unit = {},
    /** The host's capture hook (the + button); unset by default, as the workspace destinations are. */
    private val capture: () -> Unit = {},
) : LinearLayout(context) {
    private val spacePalette = if (privateMode) V12Tokens.privatePalette(context) else palette
    private val library = LinearLayout(context).apply { orientation = VERTICAL }
    private val footer = LinearLayout(context).apply { orientation = VERTICAL }

    init {
        orientation = HORIZONTAL
        setBackgroundColor(palette.page)
        addView(rail(), LayoutParams(context.v12Px(RAIL_WIDTH), MATCH_PARENT))
        addView(v12Divider(), LayoutParams(maxOf(1, context.v12Px(1)), MATCH_PARENT))
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            setBackgroundColor(spacePalette.page)
            addView(spaceSwitch(), LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                val margin = context.v12Px(12)
                setMargins(margin, margin, margin, margin / 2)
            })
            addView(ScrollView(context).apply { addView(library) }, LayoutParams(MATCH_PARENT, 0, 1f))
            addView(footer, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, LayoutParams(context.v12Px(LIBRARY_WIDTH), MATCH_PARENT))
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
        addView(TextView(context).apply {
            // The Lemma mark of the frame: the italic "l" on an accent-soft tile.
            text = "l"
            contentDescription = context.getString(R.string.b44_rail_lemma)
            v12Text(palette.accent, 26f, 700)
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.SERIF, android.graphics.Typeface.BOLD_ITALIC)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(palette.accentSoft)
                cornerRadius = context.v12Px(12).toFloat()
            }
        }, LayoutParams(context.v12Px(40), context.v12Px(40)).apply { bottomMargin = context.v12Px(16) })
        addView(ImageButton(context).apply {
            contentDescription = context.getString(R.string.b44_rail_capture)
            background = GradientDrawable().apply {
                setColor(palette.accent)
                cornerRadius = context.v12Px(16).toFloat()
            }
            scaleType = ImageView.ScaleType.CENTER
            setImageDrawable(V12IconDrawable(context, V12Icon.PLUS, palette.onAccent, context.v12Px(24)))
            isFocusable = true
            setOnClickListener { capture() }
        }, LayoutParams(context.v12Px(CAPTURE), context.v12Px(CAPTURE)).apply { bottomMargin = context.v12Px(16) })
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

    /** B44 (#89): the Personal and Private switch of the frame, on the tab switcher's own action. */
    private fun spaceSwitch() = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply {
            setColor(spacePalette.sunken)
            setStroke(maxOf(1, context.v12Px(1)), spacePalette.hairline)
            cornerRadius = context.v12Px(14).toFloat()
        }
        setPadding(context.v12Px(3), context.v12Px(3), context.v12Px(3), context.v12Px(3))
        contentDescription = context.getString(R.string.b44_sidebar_spaces)
        listOf(false to V12Icon.GLOBE, true to V12Icon.EYE_OFF).forEach { (private, icon) ->
            val active = private == privateMode
            val label = context.getString(if (private) R.string.switcher_private else R.string.switcher_personal)
            addView(object : TextView(context) {
                override fun getAccessibilityClassName(): CharSequence = android.widget.Button::class.java.name
            }.apply {
                text = label
                contentDescription = context.getString(if (private) R.string.private_tabs else R.string.personal_tabs)
                v12Text(if (active) spacePalette.text else spacePalette.muted, 13f, if (active) 600 else 500)
                gravity = Gravity.CENTER
                compoundDrawablePadding = context.v12Px(2)
                setCompoundDrawablesWithIntrinsicBounds(null,
                    V12IconDrawable(context, icon, if (active) spacePalette.text else spacePalette.muted, context.v12Px(16)), null, null)
                background = if (active) GradientDrawable().apply {
                    setColor(spacePalette.surface)
                    cornerRadius = context.v12Px(11).toFloat()
                } else null
                isSelected = active
                isEnabled = active || !private || privateAvailable
                isFocusable = true
                isClickable = true
                minHeight = context.v12Px(if (privateMode) 48 else V12Sheet.SLOT)
                setOnClickListener { if (!active) switchSpace() }
            }, LayoutParams(0, WRAP_CONTENT, 1f))
        }
    }

    /** The rows the browser menu offers for this page, in the frame's order; a row the menu hides is not drawn. */
    fun setActions(actions: List<MenuAction>) {
        library.removeAllViews()
        footer.removeAllViews()
        if (privateMode) {
            library.addView(TextView(context).apply {
                setText(R.string.b46_private_activity_note)
                v12Text(spacePalette.muted, 14f)
                setPadding(context.v12Px(12), context.v12Px(12), context.v12Px(12), context.v12Px(12))
                background = GradientDrawable().apply {
                    setColor(spacePalette.accentSoft)
                    cornerRadius = context.v12Px(12).toFloat()
                }
            }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                setMargins(context.v12Px(12), context.v12Px(6), context.v12Px(12), context.v12Px(6))
            })
        }
        val byId = actions.associateBy(MenuAction::id)
        val shape = layout(byId.keys)
        shape.sections.forEach { (title, rows) ->
            library.addView(v12GroupHeading(context, palette, context.getString(title)))
            rows.forEach { (id, icon) -> library.addView(row(byId.getValue(id).label, icon) { perform(id) }) }
        }
        if (shape.footer) {
            footer.addView(v12Hairline(context, spacePalette))
            footer.addView(row(byId.getValue(MenuIds.BackToWorkspace).label, V12Icon.EXTERNAL) { perform(MenuIds.BackToWorkspace) })
        }
    }

    private fun row(label: String, icon: V12Icon, click: () -> Unit) =
        V12Row(context, spacePalette, icon, label, height = if (privateMode) 48 else V12Sheet.SLOT).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { click() }
        }

    /** What the sidebar draws for the offered menu rows (frame native-toolbar-ipad). */
    internal data class Shape(val sections: List<Pair<Int, List<Pair<String, V12Icon>>>>, val footer: Boolean)

    companion object {
        /** Library, then Assistant, each with the rows the menu offers; Back to workspace is pinned at the bottom. */
        val SECTIONS = listOf(
            R.string.b43_sidebar_library to listOf(
                MenuIds.Bookmarks to V12Icon.BOOKMARK, MenuIds.History to V12Icon.HISTORY, MenuIds.Downloads to V12Icon.DOWNLOAD,
            ),
            R.string.b43_sidebar_assistant to listOf(
                MenuIds.PinnedAnswers to V12Icon.HINT, MenuIds.BrowsingMemories to V12Icon.LAYERS,
                MenuIds.DriveTasks to V12Icon.SMARTPHONE,
            ),
        )

        fun layout(offered: Set<String>) = Shape(
            SECTIONS.map { (title, rows) -> title to rows.filter { it.first in offered } }.filter { it.second.isNotEmpty() },
            MenuIds.BackToWorkspace in offered,
        )

        const val RAIL_WIDTH = 72
        const val LIBRARY_WIDTH = 216
        const val CAPTURE = 56

        /** B44 (#89): the browser is not one of the rail's destinations, so none is current while it is open. */
        val CURRENT: String? = null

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
