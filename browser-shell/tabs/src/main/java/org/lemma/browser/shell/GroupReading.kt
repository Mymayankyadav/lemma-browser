// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.app.Activity
import android.app.KeyguardManager
import android.os.Looper
import android.os.PowerManager
import android.view.View
import android.widget.FrameLayout
import java.net.URI
import org.lemma.browser.shell.tabs.TabDatabase

internal class ReadingSource(
    val activity: Activity, val layer: FrameLayout, val db: TabDatabase,
    val placement: ReadingPlacement, val pages: List<ReadingTarget>,
) {
    val group get() = placement.group
    val selected get() = placement.selected
    fun visible() = activity.hasWindowFocus() && foreground()

    fun foreground() = layer.isShown && layer.windowVisibility == View.VISIBLE &&
        !activity.isFinishing && !activity.isDestroyed &&
        activity.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == false &&
        activity.getSystemService(PowerManager::class.java)?.isInteractive == true

    fun settings(): TabDatabase.Reading = db.snapshot().reading(group.id)
        ?: TabDatabase.Reading(group.id, "date", null, true, 1, 480, false)

    fun previous(ask: ReadQuestion): Map<String, LastFact> = db.snapshot().readings(group.id).asSequence()
        .filter { it.what == ask.what && it.word == ask.word && (it.value != null || it.signature != null) }
        .distinctBy { it.address }.associate { it.address to LastFact(it.value, it.signature) }

    fun record(ask: ReadQuestion, rows: List<PageFinding>) {
        val dao = db.snapshot()
        db.runInTransaction(Runnable {
            check(dao.groups().any { it.id == group.id && it.putAwayAt == placement.storedGroup?.putAwayAt })
            val time = System.currentTimeMillis()
            val entries = rows.mapIndexedNotNull { index, row ->
                if (row.state == "skipped") null else TabDatabase.Finding(group.id, time, index,
                    row.page.address, row.page.title, ask.what, ask.word, row.value, row.state, row.signature)
            }
            dao.record(entries)
            dao.trimReadings(group.id)
        })
    }
}

/** Only native hosts can call these methods. A reminder opens setup unless its own Start action was taken. */
object GroupReading {
    class Ask(
        val what: String, val word: String?, val changedOnly: Boolean, val until: String, val ifMissing: String,
        val afterwards: String, handles: List<String>, val watching: () -> Boolean,
    ) {
        val handles = handles.toList()
        internal fun question() = ReadQuestion(what, word, changedOnly, until, ifMissing, afterwards)
    }

    class Row(val page: String, val value: String?, val state: String)

    fun available(host: ManualTabView, group: String): Boolean = host.groupSource(group, false) != null

    /** The notification permission dialog can take focus. This checks metadata only. */
    fun schedulable(host: ManualTabView, group: String, count: Int): Boolean {
        val source = host.groupSource(group, false) ?: return false
        return source.foreground() && count in 1..5 &&
            if (source.pages.size <= 5) source.pages.size == count else count <= source.pages.size
    }

    fun members(host: ManualTabView, group: String): List<String>? = host.groupSource(group, false)
        ?.takeIf { it.visible() && it.pages.size in 1..5 }?.pages?.map { it.handle }

    fun open(host: ManualTabView, group: String, start: Boolean): Boolean {
        if (host.readingWindow != null) return false
        val source = host.groupSource(group, false)?.takeIf { it.visible() } ?: return false
        val window = GroupReadingWindow(host, source, false, { true }, host::allowsGroupRead, null)
        return window.show(start)
    }

    fun run(host: ManualTabView, group: String, ask: Ask, done: (List<Row>?, Boolean) -> Unit): AutoCloseable? =
        begin(host, group, false, ask, ask.watching, host::allowsGroupRead, done)

    /** A live routine has its own foreground seat in this Activity. It may return the owner's
     * put-away rows after an explicit Start, but never borrows a session or returns addresses. */
    class Watched internal constructor(
        private val host: ManualTabView, private val present: () -> Boolean, private val permitsRead: (URI) -> Boolean,
    ) {
        private fun allows(address: String): Boolean {
            if (!present() || !host.allowsGroupRead(address)) return false
            val url = webAddress(address) ?: return false
            return permitsRead(URI(url.scheme, null, url.host, url.port, null, null, null))
        }

        fun members(group: String): List<String>? {
            if (Looper.myLooper() != Looper.getMainLooper() || !present()) return null
            val source = host.groupSource(group, true) ?: return null
            if (!source.visible() || source.pages.size !in 1..5 || source.pages.any { !allows(it.address) }) return null
            return source.pages.map { it.handle }
        }

        fun run(group: String, ask: Ask, done: (List<Row>?, Boolean) -> Unit): AutoCloseable? {
            if (members(group) != ask.handles) return null
            return begin(host, group, true, ask, { present() && ask.watching() }, ::allows, done)
        }
    }

    fun watched(host: ManualTabView, present: () -> Boolean, permitsRead: (URI) -> Boolean): Watched =
        Watched(host, present, permitsRead)

    private fun begin(host: ManualTabView, group: String, parked: Boolean, ask: Ask,
                      present: () -> Boolean, allowed: (String) -> Boolean,
                      done: (List<Row>?, Boolean) -> Unit): AutoCloseable? {
        if (Looper.myLooper() != Looper.getMainLooper() || host.readingWindow != null ||
            !ask.question().valid() || !present()) return null
        val source = host.groupSource(group, parked) ?: return null
        if (!source.visible() || source.pages.size !in 1..5 || source.pages.map { it.handle } != ask.handles ||
            source.pages.any { !allowed(it.address) }) return null
        val window = GroupReadingWindow(host, source, parked, present, allowed, done)
        return window.takeIf { it.show(true, ask.question()) }
    }
}
