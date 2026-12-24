// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import org.lemma.browser.shell.R
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.settings.BrowserOrigin
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebNotification
import org.mozilla.geckoview.WebNotificationDelegate
import java.util.UUID

// WebNotification.origin is Gecko's full principal, including its session context, not a URL.
internal fun BrowserOrigin.ownsNotice(principal: String, context: String): Boolean =
    context.isNotEmpty() && principal == "$value^geckoViewUserContextId=$context"

/** A browser notice is tied to one live Personal page. The system receives only a random tap token. */
internal class SiteNotices private constructor(
    private val activity: Activity,
    private val runtime: GeckoRuntime,
    val site: BrowserOrigin,
    private val storageContext: String,
    private val once: Boolean,
    private val current: () -> Boolean,
    private val consumed: () -> Unit,
    private val select: () -> Boolean,
) : AutoCloseable {
    private val manager = activity.getSystemService(NotificationManager::class.java)
    private val shown = mutableMapOf<String, WebNotification>()
    private var used = false
    private var closed = false

    private fun valid() = !closed && !activity.isDestroyed && !activity.isFinishing &&
        BrowserChromePreferences(activity).lineLook && current()

    private fun publish(notice: WebNotification) {
        if (!valid() || once && used || !manager.areNotificationsEnabled()) return
        if (Build.VERSION.SDK_INT >= 33 &&
            activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        manager.createNotificationChannel(NotificationChannel(
            CHANNEL, activity.getString(R.string.line_notice_websites), NotificationManager.IMPORTANCE_LOW
        ))
        if (manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return
        val token = UUID.randomUUID().toString()
        val intent = Intent(activity, BrowserSystemActivity::class.java)
            .setAction(ACTION)
            .setData(Uri.Builder().scheme(SCHEME).authority(activity.packageName).appendPath(token).build())
            .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
        val action = PendingIntent.getActivity(activity, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        val message = Notification.Builder(activity, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(site.host)
            .setContentText(listOfNotNull(notice.title, notice.text).filter { it.isNotBlank() }.joinToString(" · ").take(512))
            .setContentIntent(action)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setOnlyAlertOnce(true)
            .build()
        if (!notice.tag.isNullOrBlank()) removeMatching(notice)
        try {
            manager.notify(TAG + token, ID, message)
            shown[token] = notice
            used = true
            notice.show()
            if (once) consumed()
        } catch (_: SecurityException) {
            manager.cancel(TAG + token, ID)
            shown.remove(token)
        }
    }

    private fun removeMatching(notice: WebNotification) {
        val matching = shown.filterValues {
            it === notice || !notice.tag.isNullOrBlank() && it.tag == notice.tag
        }
        for (token in matching.keys) {
            shown.remove(token)
            manager.cancel(TAG + token, ID)
        }
    }

    private fun tap(token: String) {
        val notice = shown.remove(token) ?: return
        manager.cancel(TAG + token, ID)
        if (!valid()) return
        BrowserSystemActivity.afterWindowFocus(activity) { visible ->
            if (visible && valid() && select()) notice.click()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        for (token in shown.keys) manager.cancel(TAG + token, ID)
        shown.clear()
        val bridge = bridges[runtime] ?: return
        bridge.pages.remove(this)
        if (bridge.pages.isEmpty()) {
            bridges.remove(runtime)
            if (runtime.webNotificationDelegate === bridge) runtime.webNotificationDelegate = null
        }
    }

    // Gecko's callback carries an origin and private flag, but no tab id. Reject ambiguity.
    private class Bridge : WebNotificationDelegate {
        // Gecko can call from any thread. Freeze membership before dispatch so a later
        // grant from a different tab cannot adopt an earlier notification.
        private val ui = android.os.Handler(android.os.Looper.getMainLooper())
        val pages = java.util.concurrent.CopyOnWriteArraySet<SiteNotices>()
        override fun onShowNotification(notification: WebNotification) {
            if (notification.privateBrowsing) return
            val candidates = pages.toList()
            ui.post {
                candidates.singleOrNull {
                    it.site.ownsNotice(notification.origin, it.storageContext) && it.valid()
                }?.publish(notification)
            }
        }
        override fun onCloseNotification(notification: WebNotification) {
            if (notification.privateBrowsing) return
            val candidates = pages.toList()
            ui.post {
                candidates.filter {
                    it.site.ownsNotice(notification.origin, it.storageContext) && !it.closed
                }.forEach { it.removeMatching(notification) }
            }
        }
    }

    companion object {
        private const val ACTION = "org.lemma.browser.OPEN_SITE_NOTICE"
        private const val SCHEME = "lemma-site-notice"
        private const val TAG = "lemma-site-notice:"
        private const val ID = 0x4c57
        private const val CHANNEL = "lemma_browser_websites"
        private val bridges = mutableMapOf<GeckoRuntime, Bridge>()
        private var clearedOrphans = false

        fun clearAfterRestart(context: Context) {
            if (clearedOrphans) return
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.activeNotifications.filter { it.id == ID && it.tag?.startsWith(TAG) == true }
                .forEach { manager.cancel(it.tag, it.id) }
            clearedOrphans = true
        }

        fun open(activity: Activity, runtime: GeckoRuntime, site: BrowserOrigin, storageContext: String?, privateMode: Boolean,
                 once: Boolean, current: () -> Boolean, consumed: () -> Unit, select: () -> Boolean): SiteNotices? {
            if (privateMode || storageContext.isNullOrEmpty() || !current()) return null
            val bridge = bridges[runtime] ?: run {
                if (runtime.webNotificationDelegate != null) return null
                Bridge().also { bridges[runtime] = it; runtime.webNotificationDelegate = it }
            }
            if (runtime.webNotificationDelegate !== bridge || bridge.pages.any { it.site == site && it.valid() }) return null
            return SiteNotices(activity, runtime, site, storageContext, once, current, consumed, select).also { bridge.pages.add(it) }
        }

        fun dispatch(context: Context, intent: Intent): Boolean {
            if (intent.action != ACTION) return false
            val uri = intent.data ?: return true
            if (uri.scheme != SCHEME || uri.authority != context.packageName) return true
            val token = uri.pathSegments.singleOrNull() ?: return true
            bridges.values.asSequence().flatMap { it.pages.asSequence() }
                .singleOrNull { token in it.shown }?.tap(token)
            return true
        }
    }
}
