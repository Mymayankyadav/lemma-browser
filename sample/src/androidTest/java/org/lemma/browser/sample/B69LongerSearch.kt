// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Instrumentation
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import java.time.Instant
import java.util.UUID
import org.lemma.browser.shell.R
import org.lemma.browser.shell.research.*

/** A deterministic stand-in for the selected app. No account, public lookup or network connection. */
internal object B69LongerSearch {
    @JvmStatic
    fun run(activity: Activity, instrumentation: Instrumentation) {
        val remote = StandIn()
        lateinit var place: FrameLayout
        lateinit var panel: AutoCloseable
        fun ui(action: () -> Unit) {
            instrumentation.runOnMainSync(action)
            instrumentation.waitForIdleSync()
        }
        fun words() = place.descendants().filterIsInstance<TextView>().map { it.text.toString() }.toList()
        fun tap(id: Int) {
            val target = checkNotNull(place.findViewById<View>(id))
            check(target.isShown && target.performClick())
        }
        ui {
            place = FrameLayout(activity)
            activity.findViewById<ViewGroup>(android.R.id.content).addView(place,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            val disconnected = StandIn(null)
            mountLineResearch(activity, place, disconnected).use {
                check(activity.getString(R.string.line_research_connect) in words())
                check(place.findViewById<View>(R.id.research_start_button) == null)
                check(disconnected.events.isEmpty())
            }
            panel = mountLineResearch(activity, place, remote)
        }
        try {
            ui {
                check(words().any { it.contains("Fixture app") })
                check(remote.events.isEmpty())
                place.findViewById<EditText>(R.id.research_question).setText("Which dates?")
                tap(R.id.research_depth_quick)
                tap(R.id.research_start_button)
            }
            ui {
                check(remote.events == listOf("start"))
                remote.page("January 15", "First page")
            }
            ui {
                check("First page" in words() && "Second page" !in words())
                tap(R.id.research_pause_button)
            }
            ui { tap(R.id.research_resume_button) }
            ui { remote.page("January 31", "Second page") }
            ui {
                val text = words()
                check(text.filter { it in listOf("January 15", "January 31", "First page", "Second page") } ==
                    listOf("January 15", "First page", "January 31", "Second page"))
                val actions = activity.getString(R.string.line_research_actions)
                check(place.descendants().single { it.contentDescription == actions }.performClick())
            }
            ui { tap(R.id.research_stop_button) }
            ui {
                check(remote.events == listOf("start", "pause", "resume", "stop"))
                check(activity.getString(R.string.research_stopped) in words())
            }
            val next = StandIn()
            ui {
                panel.close()
                panel = mountLineResearch(activity, place, next)
                place.findViewById<EditText>(R.id.research_question).setText("Which dates?")
                tap(R.id.research_depth_quick)
                tap(R.id.research_start_button)
                next.page("January 31", "Second page")
                tap(R.id.research_report_button)
            }
            ui {
                check(next.events == listOf("start", "report"))
                check(activity.getString(R.string.line_research_asked, next.appName) in words())
                check(activity.getString(R.string.research_writing) !in words())
                next.writing()
            }
            ui {
                check(activity.getString(R.string.research_writing) in words())
                check(place.findViewById<View>(R.id.research_report_button) == null)
            }
        } finally {
            ui {
                panel.close()
                (place.parent as? ViewGroup)?.removeView(place)
            }
        }
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (i in 0 until childCount) yieldAll(getChildAt(i).descendants())
        }
    }

    private class StandIn(override val appName: String? = "Fixture app") : LineResearchHost {
        private var closed = false
        private lateinit var draft: Map<String, Any>
        private lateinit var updates: LineResearchUpdates
        private val pages = mutableListOf<LineResearchPage>()
        val events = mutableListOf<String>()
        override fun current() = !closed
        override fun joined() = !closed && appName != null
        override val reportWaitMillis = RESEARCH_REPORT_WAIT_MILLIS
        override fun report(runId: String, receipt: (Boolean) -> Unit) {
            check(runId == draft["run_id"])
            events += "report"
            receipt(true)
        }
        override fun start(draft: Map<String, Any>, updates: LineResearchUpdates) {
            check(draft["question"] == "Which dates?" && draft["depth"] == "quick" && draft["visible"] == true)
            check(draft["sources"] == emptyList<Any>())
            this.draft = draft
            this.updates = updates
            events += "start"
            reply("running")
        }
        private fun reply(state: String) {
            check(updates.accept(draft + mapOf("state" to state, "phase" to "reading", "pages_used" to pages.size)))
        }
        fun page(line: String, title: String) {
            pages += LineResearchPage(UUID.randomUUID(), Instant.ofEpochSecond(pages.size.toLong()), title,
                "https://example.org/${pages.size}", ResearchSourceStatus.READ,
                ResearchFinding(line, ResearchConfidence.OWN_PAGE))
            check(updates.sources(draft["run_id"] as String, pages.reversed()))
            reply("running")
        }
        fun writing() {
            check(updates.accept(draft + mapOf("state" to "running", "phase" to "writing", "pages_used" to pages.size)))
        }
        private fun control(id: String, event: String, state: String) {
            check(draft["run_id"] == id)
            events += event
            reply(state)
        }
        override fun pause(runId: String) = control(runId, "pause", "paused")
        override fun resume(runId: String) = control(runId, "resume", "running")
        override fun stop(runId: String) = control(runId, "stop", "stopped")
        override fun add(runId: String, address: String): Boolean = error("Unrequested page")
        override fun skip(runId: String, origin: String) = error("Unrequested skip")
        override fun open(address: String) = error("Unrequested navigation")
        override fun close() { closed = true }
    }
}
