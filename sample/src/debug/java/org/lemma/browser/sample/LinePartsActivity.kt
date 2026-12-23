// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R

/** Local synthetic controls only. No runtime, browsing account or saved text. */
class LinePartsActivity : Activity() {
    lateinit var bar: LineBar
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showParts(this)
    }

    fun display(width: Int, night: Boolean, scale: Float): Context = createConfigurationContext(
        Configuration(resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            screenWidthDp = width
            densityDpi = 320
            fontScale = scale
        },
    )

    private fun showParts(c: Context) {
        val body = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        val note = LineNote(c)
        fun item(view: View) = body.addView(view, MATCH_PARENT, WRAP_CONTENT)
        fun notice() = note.show("Saved", "Undo", { note.show("Removed") })
        val root = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(LineFill.ground.of(c))
            setPadding(c.lineDp(12), 0, c.lineDp(12), c.lineDp(20))
        }
        item(LineRows.heading(c, "Example", ::finish))
        item(LineRows.row(c, "Night", end = LineButtons.toggle(c, "Night", c.lineNight) {
            showParts(display(c.resources.configuration.screenWidthDp, it, c.resources.configuration.fontScale))
        }))
        item(LineRows.row(c, "Panel", "Example list", R.drawable.line_icon_list, onTap = {
            LineSheet(this, "Example", LineRows.list(c, listOf(
                LineRows.row(c, "One", icon = R.drawable.line_icon_book, onTap = ::notice),
                LineRows.row(c, "Two", icon = R.drawable.line_icon_file, onTap = ::notice),
            ))).show()
        }))
        item(LineRows.fact(c, "Count", "2"))
        item(LineButtons.pair(c, LineButtons.button(c, "Save", onTap = ::notice),
            LineButtons.button(c, "Back", LineButtons.Style.SECOND, ::notice)))
        item(LineButtons.button(c, "Selected", LineButtons.Style.CHOSEN, ::notice))
        item(LineButtons.tile(c, "Example", R.drawable.line_icon_file, ::notice))
        item(LineButtons.field(c, "Example"))
        item(LineButtons.slider(c, "Size", 5, 2) { note.show(it.toString()) })
        item(LineButtons.exact(c, "Example", "Copy", ::notice))
        item(LineTiles.head(c, "Example", LineTiles.Group.SEA, 2, ::notice))
        item(LineTiles.grid(c, listOf("First", "Second", "Third").mapIndexed { i, title ->
            LineTiles.Page(title, "test.example", i == 0, false, ::notice, ::notice)
        }))
        item(LineSentence(c).apply {
            setParts(listOf(LineSentence.Part("Example "), LineSentence.Part("choice", ::notice)))
        })
        item(LineStates.state(c, "Empty", "No example here"))
        item(LineStates.waiting(c, "Loading"))
        item(LineStates.waitingRows(c, 2))
        item(LineStates.state(c, "Failed", "No connection", drawing = R.drawable.line_sign_failed, failed = true))
        item(LineStrip(c, LineStrip.State.WORK, "Example", "In progress", "Pause", ::notice, ::notice,
            LineStrip.progress(c, LineStrip.State.WORK, 1, 5, "Progress", ::notice)))
        item(LineBar(c).apply {
            bind(LineBar.Model(mode = LineBar.Mode.BUBBLE, assistant = Assistant.OTHER, hint = "Example",
                assistantTap = ::notice, attach = ::notice, microphone = ::notice, submit = { notice() }), "Example")
        })
        bar = LineBar(c).apply {
            bind(LineBar.Model(label = "test.example", sign = R.drawable.line_icon_lock, pages = 10,
                assistantTap = ::notice, microphone = ::notice, copy = ::notice, profile = ::notice,
                pageList = ::notice, menu = ::notice, editing = note::editing, submit = { notice() }))
        }
        root.addView(ScrollView(c).apply { addView(body, MATCH_PARENT, WRAP_CONTENT) },
            LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.addView(note, MATCH_PARENT, WRAP_CONTENT)
        root.addView(bar, MATCH_PARENT, WRAP_CONTENT)
        setContentView(root)
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (bar.expanded) bar.closeEditor() else super.onBackPressed()
    }
}
