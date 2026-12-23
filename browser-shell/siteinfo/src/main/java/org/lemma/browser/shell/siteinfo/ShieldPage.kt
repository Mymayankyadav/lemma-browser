// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.siteinfo

import android.app.Activity
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.R
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.history.BlockedCount
import org.lemma.browser.shell.history.readingSite
import org.lemma.browser.shell.history.siteReadCount
import org.lemma.browser.shell.menuDelegate
import org.lemma.browser.shell.settings.BrowserOrigin
import org.lemma.browser.shell.settings.BrowserPreferences
import org.lemma.browser.shell.settings.SettingsEditors
import org.lemma.browser.shell.settings.TrackingProtectionMode
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.LemmaSessionRuntime
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import java.util.Locale

internal enum class KeptOut { TRACKER, ADVERT, COOKIE }

internal fun keptOutKind(antiTracking: Int): KeptOut =
    if (antiTracking and ContentBlocking.AntiTracking.AD != 0) KeptOut.ADVERT else KeptOut.TRACKER

internal class PageCounts(private val remember: ((List<BlockedCount>) -> Unit)?) {
    private val counts = IntArray(KeptOut.entries.size)
    private val pending = linkedMapOf<Pair<Long, String>, Long>()
    operator fun get(kind: KeptOut) = counts[kind.ordinal]
    val total get() = counts.sum()
    fun clear() {
        flush()
        counts.fill(0)
    }

    fun awaitingWrite(days: LongRange) = pending.entries.sumOf { (key, count) -> if (key.first in days) count else 0L }

    fun flush() {
        if (remember == null || pending.isEmpty()) return
        remember(pending.map { (key, count) -> BlockedCount(key.first, key.second, count) })
        pending.clear()
    }

    fun kept(kind: KeptOut, day: Long = LocalDate.now().toEpochDay()) {
        counts[kind.ordinal]++
        if (remember != null) {
            val key = day to kind.name
            pending[key] = (pending[key] ?: 0L) + 1
        }
    }
}

internal fun currentWeek(today: LocalDate, locale: Locale): LongRange {
    val first = WeekFields.of(locale).firstDayOfWeek
    return today.with(TemporalAdjusters.previousOrSame(first)).toEpochDay()..today.toEpochDay()
}

/** One session. Preserve callbacks owned by the page, including Java default methods. */
internal class ShieldPage(
    private val session: GeckoSession,
    private val history: HistoryStore?,
) : AutoCloseable {
    val counts = PageCounts(history?.let { it::rememberBlocked })
    private val previous = session.contentBlockingDelegate
    private val oldContent = session.contentDelegate
    private val blocking = object : ContentBlocking.Delegate {
        override fun onContentBlocked(session: GeckoSession, event: ContentBlocking.BlockEvent) {
            if (event.isBlocking) counts.kept(keptOutKind(event.antiTrackingCategory))
            previous?.onContentBlocked(session, event)
        }

        override fun onContentLoaded(session: GeckoSession, event: ContentBlocking.BlockEvent) {
            previous?.onContentLoaded(session, event)
        }
    }
    private val content = menuDelegate(GeckoSession.ContentDelegate::class.java,
        oldContent ?: object : GeckoSession.ContentDelegate {}, object : GeckoSession.ContentDelegate {
            override fun onCookieBannerHandled(session: GeckoSession) {
                counts.kept(KeptOut.COOKIE)
                oldContent?.onCookieBannerHandled(session)
            }
        })

    init {
        session.contentBlockingDelegate = blocking
        session.contentDelegate = content
        rejectCookies()
    }

    fun rejectCookies() {
        val settings = LemmaSessionRuntime.forSession(session)?.settings?.contentBlocking ?: return
        val reject = ContentBlocking.CookieBannerMode.COOKIE_BANNER_MODE_REJECT
        if (session.settings.usePrivateMode) {
            if (settings.cookieBannerModePrivateBrowsing != reject) settings.setCookieBannerModePrivateBrowsing(reject)
        } else if (settings.cookieBannerMode != reject) settings.setCookieBannerMode(reject)
    }

    fun reading(activity: Activity, site: BrowserOrigin, show: (String) -> Unit) {
        val host = readingSite(site.value) ?: return
        val zone = ZoneId.systemDefault()
        history?.query({ siteReadCount(readingPositions(), host, zone) }) { result ->
            val read = result.getOrNull() ?: return@query
            val month = read.since.month.getDisplayName(TextStyle.FULL, Locale.getDefault())
            show(activity.getString(R.string.line_site_read, read.count, month))
        }
    }

    fun sheet(
        activity: Activity, site: BrowserOrigin, backend: GeckoSiteInformation, preferences: BrowserPreferences,
    ): LineSheet = with(activity) {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun count(kind: KeptOut, name: Int, detail: Int) {
            body.addView(LineRows.row(this, getString(name), getString(detail), end =
                lineWords(counts[kind].toString(), LineTypes.title)))
        }
        count(KeptOut.TRACKER, R.string.line_site_trackers, R.string.line_site_follow)
        count(KeptOut.ADVERT, R.string.line_site_ads, R.string.line_site_faster)
        count(KeptOut.COOKIE, R.string.line_site_cookie_question, R.string.line_site_needed)
        val total = counts.total
        val number = resources.getStringArray(R.array.line_kept_numbers).getOrNull(total) ?: total.toString()
        val title = resources.getQuantityString(R.plurals.line_kept_heading, total, number)
        val notice = LineNote(this)
        val sheet = LineSheet(this, title, body, site.host, notice)
        if (history != null) {
            val week = currentWeek(LocalDate.now(), Locale.getDefault())
            val amount = lineWords("", LineTypes.title)
            val weekly = LineRows.row(this, getString(R.string.line_site_week), end = amount,
                style = LineRows.Style.SETTINGS).apply { visibility = android.view.View.GONE }
            body.addView(weekly)
            val waiting = counts.awaitingWrite(week)
            history.query({ waiting + blockedCounts(week.first, week.last).sumOf { it.number } }) { result ->
                if (sheet.isShowing && backend.matches(site)) result.getOrNull()?.let {
                    amount.text = it.toString()
                    weekly.visibility = android.view.View.VISIBLE
                }
            }
            val options = listOf(TrackingProtectionMode.STANDARD to getString(R.string.b32_settings_standard),
                TrackingProtectionMode.STRICT to getString(R.string.b32_settings_strict))
            val strict = lineWords(options.toMap().getValue(backend.trackingMode()), LineTypes.second)
            val editor = SettingsEditors(this, preferences, backend, { label, undo ->
                strict.text = options.toMap().getValue(preferences[BrowserPreferences.TrackingProtection])
                notice.show(label, getString(R.string.b32_siteinfo_undo), {
                    undo()
                    strict.text = options.toMap().getValue(preferences[BrowserPreferences.TrackingProtection])
                })
            }, { notice.show(getString(R.string.b32_siteinfo_update_failed)) })
            body.addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: android.view.View) = Unit
                override fun onViewDetachedFromWindow(view: android.view.View) = editor.close()
            })
            val off = backend.trackingOff(site)
            val action = if (off) R.string.b32_siteinfo_tracking_on else R.string.line_site_allow
            if (!off) body.addView(lineWords(getString(R.string.line_site_broken), LineTypes.second, LineWords.quiet))
            body.addView(LineRows.row(this, getString(action), onTap = {
                if (backend.matches(site) && backend.trackingOff(site) == off && backend.changeShield(site, !off)) {
                    sheet.dismiss()
                } else notice.show(getString(R.string.b32_siteinfo_update_failed))
            }))
            body.addView(LineRows.row(this, getString(R.string.line_site_strict), end = strict, onTap = {
                if (backend.matches(site)) editor.choose(getString(R.string.b32_settings_tracking),
                    BrowserPreferences.TrackingProtection, options)
            }))
        }
        sheet
    }

    override fun close() {
        if (session.contentBlockingDelegate === blocking) session.contentBlockingDelegate = previous
        if (session.contentDelegate === content) session.contentDelegate = oldContent
        counts.clear()
    }
}
