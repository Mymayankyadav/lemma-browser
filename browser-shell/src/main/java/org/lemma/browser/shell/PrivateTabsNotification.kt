// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.Manifest.permission.POST_NOTIFICATIONS
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build

/** A generic owner action; never contains a tab count, address, title or other browsing data. */
internal object PrivateTabsNotification {
    private const val CHANNEL = "lemma_private_tabs"
    private const val TAG = "lemma-private-tabs"
    private const val ID = 0x4c50

    @SuppressLint("MissingPermission")
    fun show(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled() || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                context.checkSelfPermission(POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL,
            context.getString(R.string.b49_private_notification_channel), NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getBroadcast(context, 0, PrivateTabsActivity.stopIntent(context),
            PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(context.getString(R.string.b49_private_notification_channel))
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .addAction(Notification.Action.Builder(
                Icon.createWithResource(context, android.R.drawable.ic_menu_close_clear_cancel),
                context.getString(R.string.b49_private_notification_stop), stop).build())
            .build()
        // The owner may revoke permission while the private task is open.
        runCatching { manager.notify(TAG, ID, notification) }
    }

    fun remove(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(TAG, ID)
    }
}

internal fun stopDriveAndPrivate(stopRunner: () -> Unit, stopPrivate: () -> Unit) {
    try {
        stopRunner()
    } finally {
        stopPrivate()
    }
}
