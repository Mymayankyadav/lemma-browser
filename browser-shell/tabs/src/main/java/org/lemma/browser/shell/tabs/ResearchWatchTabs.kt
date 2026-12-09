// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.tabs

import android.content.Context
import android.os.Build
import android.text.TextUtils
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import org.lemma.browser.shell.MAX_TABS
import org.lemma.browser.shell.ManualTabs
import org.lemma.browser.shell.R
import org.lemma.browser.shell.TabGroupColour
import org.lemma.browser.shell.TabSnapshot
import org.lemma.browser.shell.TabSwitcherStyle
import org.lemma.browser.shell.research.ResearchSource
import org.lemma.browser.shell.research.ResearchSourceStatus
import org.lemma.browser.shell.research.ResearchTab
import org.lemma.browser.shell.research.ResearchTabGroup

/** The Watch group's B29 tabs live in memory and display only the controller's screened projection. */
class ResearchWatchTabs(context: Context) : LinearLayout(context) {
    private val style = TabSwitcherStyle(context, privateMode = false)
    private val heading = style.text("", size = 16f).apply {
        id = R.id.research_watch_group
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
    }
    private val strip = LinearLayout(context).apply { id = R.id.research_watch_members }
    private val memberScroll = HorizontalScrollView(context).apply {
        addView(strip, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }
    private val document = style.text("").apply {
        id = R.id.research_watch_document
        setPaddingRelative(0, style.dp(8), 0, 0)
    }
    private val documentScroll = object : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val limit = style.dp((resources.configuration.screenHeightDp / 4).coerceIn(72, 200))
            val available = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) limit
            else MeasureSpec.getSize(heightMeasureSpec).coerceAtMost(limit)
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST))
        }
    }.apply {
        isNestedScrollingEnabled = true
        addView(document, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    private var active: WatchGroup? = null

    init {
        orientation = VERTICAL
        visibility = GONE
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        setPaddingRelative(style.dp(12), style.dp(8), style.dp(12), style.dp(8))
        addView(heading, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(memberScroll, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(documentScroll, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    internal fun createGroup(name: String, colour: TabGroupColour, badge: String): ResearchTabGroup {
        check(active == null) { "A research tab group is already open" }
        val group = WatchGroup(name, colour, badge)
        active = group
        val colourValue = style.groupColour(colour)
        background = style.surface(style.card, line = colourValue)
        heading.setTextColor(colourValue)
        heading.tag = group.group
        heading.text = if (badge == "claude") context.getString(R.string.research_watch_group_badge, group.group.name)
            else group.group.name
        heading.contentDescription = if (badge == "claude") {
            "${context.getString(R.string.switcher_claude_badge)}, ${group.group.name}"
        } else group.group.name
        visibility = VISIBLE
        group.showSelection()
        return group
    }

    private inner class WatchGroup(name: String, colour: TabGroupColour, badge: String) : ResearchTabGroup {
        private var tabs = emptyTabs()
        val group = tabs.tabGroups.create(name, colour, badge)
        private val projections = linkedMapOf<String, Projection>()

        override fun open(url: String): ResearchTab {
            check(active === this)
            if (projections.size == MAX_TABS) projections.values.first().close()
            check(tabs.openAddresses(listOf(url)).isNotEmpty())
            val id = checkNotNull(tabs.snapshot.selected)
            tabs.addToGroup(listOf(id), group.id)
            val member = tabs.snapshot.tabs.first { it.id == id }
            val projection = Projection(id, url, member.groupId)
            projections[id] = projection
            strip.addView(projection.button, tabs.snapshot.tabs.indexOf(member))
            showSelection()
            projection.button.post {
                if (active === this && tabs.snapshot.selected == id) reveal(projection.button)
            }
            return projection
        }

        override fun openSources(urls: List<String>): Boolean = false

        override fun discardSources(urls: Set<String>) {
            projections.values.filter { it.url in urls }.forEach(Projection::close)
        }

        override fun close() {
            if (active !== this) return
            active = null
            projections.clear()
            tabs = emptyTabs()
            strip.removeAllViews()
            document.text = ""
            heading.tag = null
            heading.text = ""
            heading.contentDescription = null
            visibility = GONE
        }

        fun showSelection() {
            val selected = tabs.snapshot.selected
            for (member in tabs.snapshot.tabs) {
                val projection = projections.getValue(member.id)
                projection.button.text = member.title.ifBlank { projection.url }
                projection.button.isSelected = member.id == selected
                projection.button.background = style.ripple(
                    style.surface(if (member.id == selected) style.purpleSoft else style.card),
                )
            }
            memberScroll.visibility = if (selected == null) GONE else VISIBLE
            documentScroll.visibility = memberScroll.visibility
            val text = projections[selected]?.body.orEmpty()
            if (document.text != text) {
                document.text = text
                documentScroll.scrollTo(0, 0)
            }
        }

        private inner class Projection(val id: String, val url: String, groupId: String?) : ResearchTab {
            var body = context.getString(R.string.research_watch_loading, url)
                private set
            val button: Button = style.button(android.R.string.ok) {
                tabs.select(id)
                showSelection()
            }.apply {
                this.id = R.id.research_watch_member
                tag = this@Projection.id
                setTag(R.id.research_watch_group, groupId)
                maxWidth = style.dp(240)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }

            override fun show(source: ResearchSource, publicText: String?) {
                if (projections[id] !== this || source.url != url) return
                tabs.rememberTitle(id, source.title)
                body = when (source.status) {
                    ResearchSourceStatus.READ -> publicText.orEmpty()
                    ResearchSourceStatus.SKIPPED -> context.getString(R.string.research_source_skipped)
                    ResearchSourceStatus.QUARANTINED -> context.getString(R.string.research_source_quarantined)
                }
                showSelection()
            }

            override fun close() {
                if (projections.remove(id) !== this) return
                body = ""
                strip.removeView(button)
                // B29 removes an empty group during a tab close. Keep the Watch group open for Resume.
                if (projections.isEmpty()) tabs = emptyTabs(tabs.snapshot.copy(tabs = emptyList(), selected = null))
                else tabs.removeForPrivate(listOf(id))
                showSelection()
            }
        }
    }

    private fun reveal(button: Button) {
        val leading = memberScroll.scrollX
        val trailing = leading + memberScroll.width
        when {
            button.left < leading -> memberScroll.smoothScrollTo(button.left, 0)
            button.right > trailing -> memberScroll.smoothScrollTo(button.right - memberScroll.width, 0)
        }
    }

    // The restored B29 snapshot preserves the group id without a save callback or a Personal store.
    private fun emptyTabs(snapshot: TabSnapshot = TabSnapshot(0L, emptyList(), null)) =
        ManualTabs(restored = snapshot, retainLastTab = true)
}
