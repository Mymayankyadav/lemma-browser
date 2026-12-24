// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals.look

import android.net.Uri
import android.view.View
import android.view.ViewGroup
import java.time.DayOfWeek
import java.time.LocalDate
import org.mozilla.geckoview.GeckoSession

interface LineHost {
    var assistant: Assistant?

    var onAssistant: (() -> Unit)?

    var openedBy: CharSequence?

    var services: LineServices

    val pages: PageEvents

    val page: PageRef?

    fun coverBar(owner: Any, covered: Boolean)

    fun note(words: CharSequence, button: CharSequence? = null, onButton: (() -> Unit)? = null)

    fun open(address: String, private: Boolean = false)
}

class PageRef(
    val id: String,
    val address: String,
    val title: String,
    val isPrivate: Boolean,
    val group: String?,
    val session: GeckoSession?,
)

interface PageEvents {
    interface Listener {
        fun loaded(page: PageRef) {}

        fun shown(page: PageRef) {}

        fun hidden(page: PageRef) {}

        fun closed(page: PageRef) {}
    }

    fun add(listener: Listener)
    fun remove(listener: Listener)
}

fun View.lineHost(): LineHost? {
    var up: Any? = this
    while (up is View) {
        if (up is LineHost) return up
        up = up.parent
    }
    return rootView.lineHostBelow()
}

private fun View.lineHostBelow(): LineHost? {
    if (this is LineHost) return this
    if (this is ViewGroup) for (i in 0 until childCount) getChildAt(i).lineHostBelow()?.let { return it }
    return null
}

class LineServices(
    val putAside: (() -> Unit)? = null,

    val pullAside: PullAside? = null,

    val follow: FollowPage? = null,

    val widgets: ((place: ViewGroup) -> Unit)? = null,

    val ways: (() -> List<Way>)? = null,

    val openWay: ((address: String) -> Unit)? = null,

    val giveToTutor: ((note: TutorNote, done: (Undo?) -> Unit) -> Unit)? = null,

    val remindMe: ((reminder: Reminder, done: (Undo?) -> Unit) -> Unit)? = null,

    val devices: ((answer: (List<OtherDevice>) -> Unit) -> Unit)? = null,

    val sendPage: ((device: OtherDevice, address: String, title: String, done: (Boolean) -> Unit) -> Unit)? = null,

    /** Accepted MIME types, image wildcard or extensions. The app decides which local files are eligible. */
    val filesThatFit: ((kinds: List<String>, largest: Long?, answer: (List<AppFile>) -> Unit) -> Unit)? = null,

    val pageChanged: ((address: String, title: String, stopped: Boolean) -> Unit)? = null,

    val sets: ((answer: (List<ReadySet>) -> Unit) -> Unit)? = null,

    val openSet: ((id: String) -> Unit)? = null,

    val nextStep: ((answer: (NextStep?) -> Unit) -> Unit)? = null,

    val openFile: (() -> Unit)? = null,

    val timeOnSites: (() -> Unit)? = null,

    val aboveOtherApps: (() -> Unit)? = null,

    val remindWeekly: ((reminder: WeeklyReminder, done: (Boolean) -> Unit) -> Unit)? = null,

    val moveInCalendar: ((title: String, from: LocalDate?, to: LocalDate) -> Unit)? = null,

    val researchPage: ((address: String, title: String) -> Unit)? = null,
)

class Way(
    val path: String,
    val name: String,
    val to: String,
    val sign: String,
    val tone: String? = null,
    val also: List<String> = emptyList(),
    val seen: Long? = null,
)

fun interface Undo { fun undo() }

interface FollowPage {
    fun isFollowed(address: String): Boolean
    fun follow(address: String, title: String)
    fun stop(address: String, done: (Undo?) -> Unit)
}

interface PullAside {
    fun follow(way: Float)
    fun release(speed: Float)
}

/** Pages carry title first, then address. */
class TutorNote(val pages: List<Pair<String, String>>, val words: String? = null, val file: Uri? = null) {
    init {
        require(pages.isNotEmpty() || (words == null && file?.scheme == "content" && !file.authority.isNullOrBlank()))
    }
}

class Reminder(val day: LocalDate, val sentence: String, val address: String)

class WeeklyReminder(val group: String, val name: String, val pages: Int, val days: Set<DayOfWeek>, val minute: Int, val on: Boolean) {
    init { require(days.isNotEmpty() && minute in 0 until 24 * 60 && pages in 1..5) }
}

class OtherDevice(val id: String, val name: String)

class AppFile(val uri: Uri, val name: String, val kind: String, val size: Long)

class ReadySet(val id: String, val title: String, val pages: Int, val ready: Int)

class NextStep(val title: String, val words: List<String>)
