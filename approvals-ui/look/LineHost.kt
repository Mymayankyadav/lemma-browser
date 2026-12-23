// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals.look

import android.net.Uri
import android.view.View
import android.view.ViewGroup
import java.time.DayOfWeek
import java.time.LocalDate
import org.mozilla.geckoview.GeckoSession

/**
 * The browser view of a window, seen from the views around it and from the features beside it. `B29TabView` is the only
 * one that implements it. Everything that comes later goes through this door, so that nobody else has to change that file.
 */
interface LineHost {
    /** The app that listens to the page on the screen, or null. The sign in the bar shows its colour. */
    var assistant: Assistant?

    /** A tap on the sign at the left end of the bar. Null: nothing happens, and TalkBack does not offer it. */
    var onAssistant: (() -> Unit)?

    /** The name of the app that sent the last link from outside, for example "Mail". It is read once and never stored. */
    var openedBy: CharSequence?

    /** What the app around the browser can do. Set by the app before the first page is shown. */
    var services: LineServices

    /** News about pages. */
    val pages: PageEvents

    /** The page on the screen, or null while a list, a sheet of its own or a locked private page is there. */
    val page: PageRef?

    /**
     * Something stands where the bar stands: the strip of a working app, the bubble, the pen. The bar is gone as long
     * as at least one owner covers it, and comes back with the last one. Calling it twice for one owner changes nothing.
     */
    fun coverBar(owner: Any, covered: Boolean)

    /** One line above the bar, for six seconds, with at most one button. A new line takes the place of the old one. */
    fun note(words: CharSequence, button: CharSequence? = null, onButton: (() -> Unit)? = null)

    /** Opens an address as a new page and shows it. */
    fun open(address: String, private: Boolean = false)
}

/** One open page. [session] is null while the page sleeps. */
class PageRef(
    val id: String,
    val address: String,
    val title: String,
    val isPrivate: Boolean,
    /** The id of its group, or null for a single page. */
    val group: String?,
    val session: GeckoSession?,
)

/** All calls come on the main thread. A listener that throws must not stop the others. */
interface PageEvents {
    interface Listener {
        /** The page has loaded completely. */
        fun loaded(page: PageRef) {}

        /** It is the page on the screen now. */
        fun shown(page: PageRef) {}

        /** Something else is on the screen now: another page, a list, or Lemma. */
        fun hidden(page: PageRef) {}

        /** It was closed or put away. */
        fun closed(page: PageRef) {}
    }

    fun add(listener: Listener)
    fun remove(listener: Listener)
}

/** The browser view of this window: one of the views around this one, or one below the same root. */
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

/**
 * What only the app around the browser can do. **A function that is null cannot be done here, and its row or button is
 * not drawn.** So the browser is complete without any of them, and each one appears by itself once the app has it.
 *
 * Every answer comes on the main thread, once. An answer that does not come within ten seconds counts as "no".
 * No function may be called for a private page, except [putAside] and [pullAside].
 */
class LineServices(
    /** Puts the page aside: it becomes the button beside the bar. Row "Put it aside" (427, 450) and the pull on the bar. */
    val putAside: (() -> Unit)? = null,

    /** The same, led by his finger on the bar. Null: the bar decides by itself and calls [putAside]. */
    val pullAside: PullAside? = null,

    /** Null until the widgets are built: the row "Tell me when this changes" is then not drawn. */
    val follow: FollowPage? = null,

    /** Puts one wide or two half widgets into their place on the first page (first-widget). Null until the widgets are built: there is no such place then. */
    val widgets: ((place: ViewGroup) -> Unit)? = null,

    /** "/" in the bar: Lemma's places, newest list. Null while the app gives none: "/" is then nothing special. */
    val ways: (() -> List<Way>)? = null,

    /** Opens a page of Lemma by its address in the web app. The page in the browser stays open. */
    val openWay: ((address: String) -> Unit)? = null,

    /** "Give it to the tutor", "Study it in the tutor", "Give all three to the tutor", "Give it both". */
    val giveToTutor: ((note: TutorNote, done: (Undo?) -> Unit) -> Unit)? = null,

    /** "Remind me on the 10th". */
    val remindMe: ((reminder: Reminder, done: (Undo?) -> Unit) -> Unit)? = null,

    /** His other devices, without this one. */
    val devices: ((answer: (List<OtherDevice>) -> Unit) -> Unit)? = null,

    /** "Open it on the iPad": one page to one device. */
    val sendPage: ((device: OtherDevice, address: String, title: String, done: (Boolean) -> Unit) -> Unit)? = null,

    /** Files of Lemma that fit what a site asks for, newest first, at most five (473). */
    val filesThatFit: ((kinds: List<String>, largest: Long?, answer: (List<AppFile>) -> Unit) -> Unit)? = null,

    /** A page he watches has changed, or cannot be watched any longer ([stopped]). Makes one notice. */
    val pageChanged: ((address: String, title: String, stopped: Boolean) -> Unit)? = null,

    /** The sets he is preparing (441). */
    val sets: ((answer: (List<ReadySet>) -> Unit) -> Unit)? = null,

    /** Opens one of these sets in Life. */
    val openSet: ((id: String) -> Unit)? = null,

    /** The next step of his plan (443). */
    val nextStep: ((answer: (NextStep?) -> Unit) -> Unit)? = null,

    /** "Open a file from this phone" (430) and the clip in the bar on Lemma's own pages. */
    val openFile: (() -> Unit)? = null,

    /** "Time on sites" (430). */
    val timeOnSites: (() -> Unit)? = null,

    /** Android's own small window (450). */
    val aboveOtherApps: (() -> Unit)? = null,

    /** "Set it up" and "Don’t remind me" (509): one notice a week. The answer is false if Android shows no notices. */
    val remindWeekly: ((reminder: WeeklyReminder, done: (Boolean) -> Unit) -> Unit)? = null,

    /** "Move it in my calendar" (511): opens Lemma's calendar with the new day filled in. He saves it there. */
    val moveInCalendar: ((title: String, from: LocalDate?, to: LocalDate) -> Unit)? = null,
)

/**
 * One place that "/" leads to. [path] and [name] are shown as they are. [to] is an address of the web app, `web:<list>` for a list of the browser, or an https address.
 * [sign] is a name of LineIcons, [tone] a fill of the colour table (null: neel), [also] other words that find it, [seen] when it was opened last, in ms.
 * The rule that finds the places is the one of ways.ts in Today's plan; both pass the lines of ways.test.json.
 */
class Way(
    val path: String,
    val name: String,
    val to: String,
    val sign: String,
    val tone: String? = null,
    val also: List<String> = emptyList(),
    val seen: Long? = null,
)

/** Takes back what was just done, if it is not too late. */
fun interface Undo { fun undo() }

/**
 * "Tell me when this changes" (430). His Lemma server looks at the page, never the phone. [follow] opens the sheet in which he says how often and until when.
 * [isFollowed] answers at once, from what the app knows.
 */
interface FollowPage {
    fun isFollowed(address: String): Boolean
    fun follow(address: String, title: String)
    fun stop(address: String, done: (Undo?) -> Unit)
}

/** [follow] gets the way down in dp since the finger touched the bar; [release] the speed downwards in dp per ms. The app decides by the motion table whether the page goes aside. */
interface PullAside {
    fun follow(way: Float)
    fun release(speed: Float)
}

/** [words] are what he marked or the answer he read. [file] is only set for a PDF. */
class TutorNote(val pages: List<Pair<String, String>>, val words: String? = null, val file: Uri? = null) {
    init { require(pages.isNotEmpty()) }
}

/** [sentence] becomes the title of the task, [address] stands in its note. */
class Reminder(val day: LocalDate, val sentence: String, val address: String)

/** For one group of pages. [on] false takes the reminder away. [minute] counts from midnight, on the phone's own clock. */
class WeeklyReminder(val group: String, val name: String, val pages: Int, val days: Set<DayOfWeek>, val minute: Int, val on: Boolean) {
    init { require(days.isNotEmpty() && minute in 0 until 24 * 60 && pages in 1..5) }
}

class OtherDevice(val id: String, val name: String)

class AppFile(val uri: Uri, val name: String, val kind: String, val size: Long)

class ReadySet(val id: String, val title: String, val pages: Int, val ready: Int)

/** [words] are at most twelve words of its topic, in small letters. */
class NextStep(val title: String, val words: List<String>)
