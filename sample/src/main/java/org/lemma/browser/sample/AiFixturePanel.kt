// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.core.LookupPrototypeOpenResult
import org.lemma.browser.core.LookupPrototypeSession
import org.lemma.browser.core.ProfileManager
import org.lemma.browser.shell.ManualTabView

/** Drives the B6 synthetic lookup boundary from explicit foreground controls in the debug sample. */
internal class AiFixturePanel(
    private val activity: MainActivity,
    private val personalSelection: () -> ManualTabView.SelectedTab?,
) : LinearLayout(activity) {
    private var grant: AiFixtureGrant? = null
    private val tabs = mutableListOf<AiFixtureTab>()
    private var selected: AiFixtureTab? = null
    private val permit = button(R.string.allow_ai_fixture) {
        if (activity.hasWindowFocus()) {
            val manager = ProfileManager(activity, ::hasForegroundGrant)
            grant = AiFixtureGrant(manager.lookupSessions, manager::stopLookupPrototype)
            render()
        }
    }
    private val status = TextView(activity).apply {
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val marker = TextView(activity)
    private val notice = TextView(activity).apply { visibility = GONE }
    private val tabRow = LinearLayout(activity)
    private val tabStrip = HorizontalScrollView(activity).apply { addView(tabRow) }
    private val open = button(R.string.new_ai_tab) { openTab(transfer = false) }
    private val actions = LinearLayout(activity).apply {
        addView(open)
        addView(button(R.string.attach_ai_tab) { openTab(transfer = true) })
        addView(button(R.string.stop_ai, ::stop))
    }
    private val attachedActions = LinearLayout(activity).apply {
        addView(button(R.string.take_back) {
            grant?.takeBack()
            render()
        })
        addView(button(R.string.follow_fixture) {
            if (grant?.follow() != true) render()
        })
    }

    init {
        orientation = VERTICAL
        addView(permit)
        addView(status)
        addView(marker)
        addView(notice)
        addView(tabStrip)
        addView(actions)
        addView(attachedActions)
        render()
    }

    private fun hasForegroundGrant(): Boolean =
        grant != null && activity.hasWindowFocus() && !activity.isFinishing && !activity.isDestroyed

    private fun openTab(transfer: Boolean) {
        val owner = grant ?: return
        if (!hasForegroundGrant()) return
        val source = if (transfer) personalSelection() else null
        if (transfer && source?.address != READ_FIXTURE) {
            showNotice(R.string.ai_fixture_address_required)
            return
        }
        notice.visibility = GONE
        val tab = AiFixtureTab()
        val lease = try {
            owner.sessions.open(
                AI_PROFILE,
                source?.address ?: READ_FIXTURE,
                tab::recordOpen,
                { title ->
                    tab.marker = title
                    if (selected === tab) render()
                },
            )
        } catch (_: IllegalStateException) {
            showNotice(R.string.ai_tab_open_failed)
            return
        }
        if (grant !== owner) {
            lease.close()
            return
        }
        owner.takeBack()
        tabs.add(tab)
        selected = tab
        tab.onOpen { result -> completeOpen(tab, lease, source, result) }
        lease.onClosed {
            if (grant === owner && !hasForegroundGrant()) {
                stop()
                return@onClosed
            }
            if (tabs.remove(tab) && selected === tab) {
                owner.takeBack()
                selected = tabs.lastOrNull()
            }
            render()
        }
        render()
    }

    private fun completeOpen(
        tab: AiFixtureTab,
        lease: LookupPrototypeSession,
        source: ManualTabView.SelectedTab?,
        result: LookupPrototypeOpenResult,
    ) {
        if (tab !in tabs) return
        if (result != LookupPrototypeOpenResult.OPENED) {
            showNotice(R.string.ai_tab_open_failed)
            return
        }
        if (selected === tab && source != null && personalSelection() == source) {
            grant?.attach(lease) { selected === tab && hasForegroundGrant() }
        }
        render()
    }

    fun stop() {
        val owner = grant ?: return
        grant = null
        selected = null
        tabs.clear()
        owner.stop()
        notice.visibility = GONE
        render()
    }

    private fun render() {
        val authorized = grant != null
        val attached = grant?.attached == true
        permit.visibility = if (authorized) GONE else VISIBLE
        status.visibility = if (authorized) VISIBLE else GONE
        actions.visibility = status.visibility
        tabStrip.visibility = if (tabs.isEmpty()) GONE else VISIBLE
        attachedActions.visibility = if (attached) VISIBLE else GONE
        marker.visibility = if (selected?.marker == null) GONE else VISIBLE
        marker.text = selected?.marker
        status.setText(when {
            attached -> R.string.ai_controls_isolated_tab
            selected?.opened == true -> R.string.ai_isolated_tab_read_only
            selected != null -> R.string.ai_tab_opening
            else -> R.string.ai_fixture_allowed
        })
        tabRow.removeAllViews()
        tabs.forEachIndexed { index, tab ->
            tabRow.addView(Button(activity).apply {
                text = resources.getString(R.string.ai_tab_number, index + 1)
                isAllCaps = false
                isSelected = selected === tab
                setOnClickListener {
                    if (selected !== tab) {
                        grant?.takeBack()
                        selected = tab
                        render()
                    }
                }
            })
        }
    }

    private fun showNotice(message: Int) {
        notice.setText(message)
        notice.visibility = VISIBLE
    }

    private fun button(label: Int, action: () -> Unit) = Button(activity).apply {
        setText(label)
        isAllCaps = false
        setOnClickListener { action() }
    }

    private companion object {
        const val READ_FIXTURE = CATALOGUE + "b6/read"
        const val AI_PROFILE = "ai:b7-fixture"
    }
}
