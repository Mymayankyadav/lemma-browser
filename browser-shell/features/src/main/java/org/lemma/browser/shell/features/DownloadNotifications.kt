// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.Manifest.permission.POST_NOTIFICATIONS
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import org.lemma.browser.shell.R

internal enum class DownloadCommand { PAUSE, RESUME, CANCEL, NOW }

internal class DownloadNotifications(private val context: Context) {
    private val manager get() = context.getSystemService(NotificationManager::class.java)

    @SuppressLint("MissingPermission")
    fun update(record: DownloadRecord) {
        val playing = record.state == DownloadState.DOWNLOADING
        val waiting = record.state == DownloadState.WAITING_WIFI
        if (!playing && !waiting && record.state != DownloadState.PAUSED) return remove(record.id)
        if (!manager.areNotificationsEnabled() || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                context.checkSelfPermission(POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL,
            context.getString(R.string.browser_downloads_channel), NotificationManager.IMPORTANCE_LOW))
        val size = record.totalBytes
        val determinate = size != null && size > 0
        val progress = if (determinate) (record.bytesDownloaded * 100.0 / checkNotNull(size)).toInt().coerceIn(0, 100) else 0
        val status = when {
            waiting && size != null -> context.getString(R.string.line_download_waits_wifi_size,
                android.text.format.Formatter.formatShortFileSize(context, size))
            waiting -> context.getString(R.string.line_download_waits_wifi)
            !playing -> context.getString(R.string.browser_download_paused)
            record.restarted -> context.getString(R.string.browser_download_restarted)
            else -> context.getString(R.string.browser_download_running)
        }
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(record.name)
            .setContentText(status)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(true)
            .setProgress(100, progress, playing && !determinate)
            .apply {
                if (waiting) addAction(action(record.id, DownloadCommand.NOW))
                else if (!playing || record.canPause) {
                    addAction(action(record.id, if (playing) DownloadCommand.PAUSE else DownloadCommand.RESUME))
                }
            }
            .addAction(action(record.id, DownloadCommand.CANCEL))
            .build()
        // Revocation can race the permission check while a download is active.
        runCatching { manager.notify(TAG + record.id, NOTIFICATION, notification) }
    }

    fun remove(id: String) {
        manager.cancel(TAG + id, NOTIFICATION)
    }

    fun clearInterrupted() {
        manager.activeNotifications.forEach { notification ->
            if (notification.id == NOTIFICATION && notification.tag?.startsWith(TAG) == true) {
                manager.cancel(notification.tag, NOTIFICATION)
            }
        }
    }

    private fun action(id: String, command: DownloadCommand): Notification.Action {
        val (label, icon) = when (command) {
            DownloadCommand.PAUSE -> R.string.browser_pause to android.R.drawable.ic_media_pause
            DownloadCommand.RESUME -> R.string.browser_download_resume to android.R.drawable.ic_media_play
            DownloadCommand.NOW -> R.string.line_download_now to android.R.drawable.ic_media_play
            DownloadCommand.CANCEL -> android.R.string.cancel to android.R.drawable.ic_menu_close_clear_cancel
        }
        val intent = Intent(context, BrowserSystemActivity::class.java)
            .setAction(ACTION + command.name)
            .setData(Uri.Builder().scheme("lemma-download").authority(context.packageName).appendPath(id).build())
            .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
        val event = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        return Notification.Action.Builder(Icon.createWithResource(context, icon), context.getString(label), event).build()
    }

    companion object {
        private const val CHANNEL = "lemma_browser_downloads"
        private const val TAG = "lemma-download:"
        private const val ACTION = "org.lemma.browser.download."
        private const val NOTIFICATION = 0x4c44
        private val idPattern = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

        /** The immutable PendingIntent targets the shell's existing non-exported helper. */
        fun dispatch(context: Context, intent: Intent): Boolean {
            val action = intent.action?.takeIf { it.startsWith(ACTION) } ?: return false
            val data = intent.data
            val id = data?.pathSegments?.singleOrNull()?.takeIf(idPattern::matches)
            val command = DownloadCommand.entries.firstOrNull { it.name == action.removePrefix(ACTION) }
            if (id != null && command != null && data != null &&
                data.scheme == "lemma-download" && data.authority == context.packageName) {
                DownloadController.forContext(context).control(id, command)
            }
            return true
        }
    }
}
