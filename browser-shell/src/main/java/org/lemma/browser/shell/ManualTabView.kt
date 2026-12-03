// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.app.Activity
import android.os.Build
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.core.BrowserPage
import org.lemma.browser.core.ProfileManager
import java.io.File
import java.io.IOException

/** A foreground tray. It owns each page until that tab or this host closes. */
class ManualTabView private constructor(
    private val activity: Activity,
    private val startPage: String,
    private val privateMode: Boolean,
    private val store: PersonalTabStore?,
    private val openPrivate: (() -> Unit)?,
    extraControls: List<Button>,
) : LinearLayout(activity), AutoCloseable {
    private val profileManager = ProfileManager(activity)
    private var restoreFailed = false
    private val tabs = ManualTabs(
        restored = try {
            store?.load()
        } catch (_: IOException) {
            restoreFailed = true
            null
        },
        retainLastTab = !privateMode,
        save = { before, after -> store?.save(before, after) },
    )
    private val pages = mutableMapOf<String, BrowserPage>()
    private val generations = mutableMapOf<String, Any>()
    private val titles = mutableMapOf<String, String>()
    private val viewport = FrameLayout(activity)
    private val tabRow = LinearLayout(activity)
    private val newTab = button(R.string.new_tab) { update { tabs.open() } }
    private val pageTitle = TextView(activity)
    private val notice = TextView(activity).apply {
        visibility = GONE
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private var attached: String? = null

    init {
        orientation = VERTICAL
        isSaveFromParentEnabled = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        addView(pageTitle)
        addView(viewport, LayoutParams(MATCH_PARENT, 0, 1f))
        addView(notice)
        addView(TextView(activity).apply {
            setText(if (privateMode) R.string.private_tabs else R.string.personal_tabs)
            accessibilityHeadingIfSupported()
        })
        addView(HorizontalScrollView(activity).apply { addView(tabRow) })
        addView(LinearLayout(activity).apply {
            addView(newTab)
            if (privateMode) addView(button(R.string.done_private_tabs) { activity.finish() })
            else if (openPrivate != null) addView(button(R.string.private_tabs, openPrivate))
        })
        extraControls.forEach(::addView)
        update { tabs.initialize() }
        if (restoreFailed) showNotice(R.string.tab_restore_failed)
    }

    private fun update(change: () -> Unit) {
        try {
            change()
            notice.visibility = GONE
        } catch (_: IOException) {
            showNotice(R.string.tab_save_failed)
        }
        val state = tabs.snapshot
        val surviving = state.tabs.mapTo(mutableSetOf(), ManualTab::id)
        (generations.keys - surviving).forEach { id ->
            generations.remove(id)
            titles.remove(id)
            pages.remove(id)?.let { page ->
                if (page.view.parent === viewport) viewport.removeView(page.view)
                page.close()
            }
        }
        if (state.tabs.isEmpty()) {
            activity.finish()
            return
        }
        renderTray(state)
        newTab.isEnabled = state.tabs.size < MAX_TABS
        if (attached != state.selected) {
            viewport.removeAllViews()
            attached = state.selected
            renderPage(state.tabs.first { it.id == attached })
        }
    }

    private fun renderTray(snapshot: TabSnapshot) {
        tabRow.removeAllViews()
        snapshot.tabs.forEachIndexed { index, tab ->
            val label = resources.getString(
                if (privateMode) R.string.private_tab_number else R.string.personal_tab_number, index + 1,
            )
            tabRow.addView(LinearLayout(activity).apply {
                addView(Button(activity).apply {
                    text = label
                    isAllCaps = false
                    isSelected = tab.id == snapshot.selected
                    setOnClickListener { update { tabs.select(tab.id) } }
                })
                addView(ImageButton(activity).apply {
                    setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
                    contentDescription = resources.getString(R.string.close_tab, label)
                    val minSize = (48 * resources.displayMetrics.density).toInt()
                    minimumWidth = minSize
                    minimumHeight = minSize
                    setOnClickListener { update { tabs.close(tab.id) } }
                })
            })
        }
    }

    private fun renderPage(tab: ManualTab) {
        updateTitle(titles[tab.id] ?: resources.getString(R.string.tab_loading))
        val page = pages[tab.id] ?: openPage(tab)
        if (page != null) {
            viewport.addView(page.view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            return
        }
        updateTitle(resources.getString(R.string.tab_open_failed))
        viewport.addView(button(R.string.tab_retry) {
            viewport.removeAllViews()
            renderPage(tab)
        }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
    }

    private fun openPage(tab: ManualTab): BrowserPage? {
        val generation = Any()
        generations[tab.id] = generation
        val onTitle: (String) -> Unit = { title ->
            if (generations[tab.id] === generation) {
                titles[tab.id] = title
                if (attached == tab.id) updateTitle(title)
            }
        }
        return try {
            val page = if (privateMode) {
                profileManager.openPrivate(activity, startPage, onTitle)
            } else {
                profileManager.openPersonal(activity, tab.address ?: startPage, onTitle) { location ->
                    if (generations[tab.id] === generation && location != "about:blank") {
                        try {
                            tabs.remember(tab.id, store?.addressFor(location))
                        } catch (_: IOException) {
                            showNotice(R.string.tab_save_failed)
                        }
                    }
                }
            }
            pages[tab.id] = page
            titles[tab.id]?.let(::updateTitle)
            page
        } catch (failure: Exception) {
            if (failure !is IllegalStateException && failure !is IOException) throw failure
            generations.remove(tab.id)
            titles.remove(tab.id)
            null
        }
    }

    private fun updateTitle(title: String) {
        activity.title = title
        pageTitle.text = title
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

    private fun TextView.accessibilityHeadingIfSupported() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
    }

    override fun close() {
        generations.clear()
        viewport.removeAllViews()
        pages.values.forEach(BrowserPage::close)
        pages.clear()
        titles.clear()
    }

    companion object {
        fun personal(
            activity: Activity,
            startPage: String,
            restorableAddresses: Set<String>,
            openPrivate: (() -> Unit)? = null,
            extraControls: List<Button> = emptyList(),
        ): ManualTabView = ManualTabView(
            activity, startPage, false,
            PersonalTabStore(File(activity.noBackupFilesDir, "manual-personal-tabs.v1"), restorableAddresses),
            openPrivate, extraControls,
        )

        internal fun privateTabs(activity: Activity, startPage: String): ManualTabView =
            ManualTabView(activity, startPage, true, null, null, emptyList())
    }
}
