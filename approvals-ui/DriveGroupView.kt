// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.core.R

/**
 * All callbacks are native owner controls. The host must pause and rebind before changing selection. With [stop] the
 * group stands in for the paused band: its heading keeps Stop on the screen while the tabs scroll under it.
 */
class DriveGroupView(context: Context, model: DriveGroupPresentation,
                     select: (String) -> Unit, openPrivate: () -> Unit, close: (String) -> Unit,
                     resume: (String) -> Unit, takeOver: () -> Unit, end: () -> Unit,
                     switchMode: ((String) -> Unit)? = null,
                     openPersonal: ((String) -> Unit)? = null,
                     taskChat: (() -> Unit)? = null,
                     stop: (() -> Unit)? = null, stopDescription: String? = null) : LinearLayout(context) {
    private val named = mutableMapOf<String, MutableList<(String?) -> Unit>>()
    private var titles = emptyMap<String, String?>()
    private val tones = DriveTones.of(context)
    private val body = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(22), dp(20), dp(16))
    }
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    /** Stop in the heading, or null while the band above the group has it. */
    internal var stopControl: Button? = null
        private set

    /**
     * The page titles by tab reference. A missing or null one shows no name, and any of them can go at any time: the texts
     * and the TalkBack texts change within this call. The caller decides which titles may be shown now.
     */
    fun titles(titles: Map<String, String?>) {
        if (titles == this.titles) return
        this.titles = titles.toMap()
        named.forEach { (ref, set) -> set.forEach { it(titles[ref]) } }
    }

    init {
        orientation = VERTICAL
        isSaveFromParentEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (android.os.Build.VERSION.SDK_INT >= 30) importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        setBackgroundColor(tones.card)
        val heading = DriveSentenceView(context, DriveSentenceLook(tones.text, tones.muted, firstSp = 21.5f, restSp = 15f, gap = 5f)).apply {
            text = model.heading
            driveHeading()
        }
        val controls = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(DriveIconButton(context, DriveIcon.PLUS, tones.accent, 24).apply {
                text = context.getString(R.string.b59_new_private_short)
                setOnClickListener { openPrivate() }
            }, LayoutParams(dp(48), dp(48)).apply { marginEnd = if (stop == null) -dp(12) else dp(4) })
            if (stop != null) addView(DriveButton(context).apply {
                text = context.getString(R.string.b59_stop)
                contentDescription = stopDescription
                look(tones.button(DriveButtonKind.SOFT), tones, height = 48)
                setPadding(dp(18), dp(8), dp(18), dp(8))
                setOnClickListener { stop() }
                stopControl = this
            }, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        // Large text would fill the screen with a heading that stays, so there only its controls stay.
        val beside = stop == null || resources.configuration.fontScale < 1.5f
        val head = LinearLayout(context).apply {
            orientation = VERTICAL
            if (beside) addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(heading, LayoutParams(0, WRAP_CONTENT, 1f))
                addView(controls)
            }) else addView(heading)
            addView(TextView(context).apply {
                text = context.getString(R.string.b50_paused_inspect).driveDots()
                driveText(tones.violet.ink, 15f)
            }, context.driveBelow(4))
        }
        if (stop == null) body.addView(head) else {
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.END
                setPadding(dp(20), dp(12), dp(20), dp(12))
                addView(if (beside) head else controls, LayoutParams(if (beside) MATCH_PARENT else WRAP_CONTENT, WRAP_CONTENT))
            })
            addView(context.driveRule(tones.hairline))
            if (!beside) body.addView(head)
        }
        addView(ScrollView(context).apply {
            isSaveFromParentEnabled = false
            addView(body)
        }, LayoutParams(MATCH_PARENT, 0, 1f))
        val grid = DriveTileGrid(context)
        body.addView(grid, context.driveBelow(if (stop != null && beside) 0 else 18))
        model.rows.forEach { row ->
            val cell = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            grid.addView(cell)
            val personalAction = if (openPersonal != null &&
                row.profile == org.lemma.browser.agent.tabs.DriveTabProfile.PRIVATE) DriveButton(context).apply {
                text = "Open in Personal tab"
                look(tones.mint, tones, height = 48)
                narrow()
                visibility = GONE
                setOnClickListener { openPersonal(row.ref) }
            } else null
            // The browser never closes a task's last tab, so that tile gets no close control.
            val closes = model.rows.size > 1
            val tile = DriveTabTile(context, row, tones, closes).apply {
                setOnClickListener { select(row.ref) }
                if (personalAction != null) {
                    setOnLongClickListener {
                        personalAction.visibility = VISIBLE
                        personalAction.requestFocus()
                        true
                    }
                    hint = "Long press for Open in Personal tab"
                }
            }
            named.getOrPut(row.ref) { mutableListOf() } += { tile.title = it }
            cell.addView(FrameLayout(context).apply {
                addView(tile, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                if (closes) addView(DriveIconButton(context, DriveIcon.CLOSE, tile.ink, 18).apply {
                    text = context.getString(R.string.b59_close_tab, row.badge)
                    setOnClickListener { close(row.ref) }
                }, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END).apply { topMargin = -dp(2) })
            })
            if (personalAction != null) cell.addView(personalAction, context.driveBelow(8))
        }
        // What belongs to one tab but is not the tab itself stands under the grid, so that the tiles stay in line.
        model.rows.forEach { row ->
            val switch = switchMode?.takeIf { row.selected }
            if (switch != null || row.opener != null) body.addView(tabNote(model, row, switch, close), context.driveBelow(12))
        }
        // Beside "Task chat" on a phone the two take one line, as in the frame.
        val newTab = DriveSentenceButton(context, DriveSentenceLook(tones.onAccent, tones.onAccent, firstSp = 16f, restSp = 12.5f,
            gap = 1f, boxIcon = DriveIcon.PLUS, boxSize = 22f), tones.button(DriveButtonKind.PRIMARY), if (taskChat == null) 22 else 14).apply {
            text = context.getString(R.string.b50_new_private)
            contentDescription = "+ · $text"
            setOnClickListener { openPrivate() }
        }
        body.addView(if (taskChat == null) newTab else DriveRow(context, DriveRow.Kind.LEAD).apply {
            addView(DriveButton(context).apply {
                text = context.getString(R.string.b59_task_chat)
                look(tones, DriveButtonKind.OUTLINED)
                setPadding(dp(16), dp(8), dp(16), dp(8))
                setOnClickListener { taskChat() }
            })
            addView(newTab)
        }, context.driveBelow(18))
        body.addView(context.driveRule(tones.hairline).apply { layoutParams = context.driveBelow(22, dp(1)) })
        body.addView(DriveTabActivity.view(context, model, takeOver, resume) { ref, set ->
            named.getOrPut(ref) { mutableListOf() } += set
        }, context.driveBelow(18))
        body.addView(DriveButton(context).apply {
            text = context.getString(R.string.b50_end_drive)
            look(tones, DriveButtonKind.DANGER)
            setOnClickListener { end() }
        }, context.driveBelow(10))
        body.addView(View(context).apply { minimumHeight = dp(8) })
    }

    /** One tab's own line: its badge, the switch of the selected tab, and where a pop-up came from with its way back. */
    private fun tabNote(model: DriveGroupPresentation, row: DriveGroupRow, switchMode: ((String) -> Unit)?,
                        close: (String) -> Unit) = LinearLayout(context).apply {
        val private = row.profile == org.lemma.browser.agent.tabs.DriveTabProfile.PRIVATE
        driveCardShape(tones.sand, tones.hairline)
        setPadding(dp(16), dp(10), dp(10), dp(if (row.opener == null) 10 else 14))
        addView(DriveRow(context, DriveRow.Kind.SPREAD).apply {
            addView(TextView(context).apply {
                text = row.badge
                driveBadge((if (private) tones.violet else tones.mint).let { DriveTone(it.fill, it.ink) },
                    if (private) DriveIcon.PRIVATE else DriveIcon.PERSONAL)
            })
            if (switchMode != null) addView(DriveButton(context).apply {
                text = "Switch to " + if (private) "Personal" else "Private"
                look(tones.button(DriveButtonKind.OUTLINED), tones, height = 48)
                setOnClickListener { switchMode(row.ref) }
            })
        }, context.driveBelow(0))
        if (row.opener != null) {
            val parent = model.rows.firstOrNull { it.ref == row.opener }
            addView(TextView(context).apply {
                driveText(tones.muted, 14f)
                text = (context.getString(R.string.b50_opened_by, parent?.number ?: row.opener.removePrefix("t")) +
                    if (parent?.profile == row.profile) " · " + context.getString(
                        if (private) R.string.b50_same_temporary else R.string.b50_same_regular)
                    else "").driveDots()
            }, context.driveBelow(8))
            addView(TextView(context).apply {
                text = context.getString(R.string.b50_drive_paused)
                driveText(tones.muted, 14f)
            }, context.driveBelow(2))
            if (parent != null) addView(DriveButton(context).apply {
                text = context.getString(R.string.b50_close_return, parent.number)
                look(tones.button(DriveButtonKind.OUTLINED), tones, height = 48)
                setOnClickListener { close(row.ref) }
            }, context.driveBelow(10))
        }
    }
}
