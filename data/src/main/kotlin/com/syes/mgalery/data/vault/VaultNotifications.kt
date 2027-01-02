package com.syes.mgalery.data.vault

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.syes.mgalery.data.R

internal const val VAULT_NOTIFICATION_ID = 7001
internal const val VAULT_CHANNEL_ID = "vault"

/** Veil's gallery activity (the app module owns it, so :data can only name it). */
private const val MAIN_ACTIVITY = "com.syes.mgalery.MainActivity"

/**
 * The ONE low-importance notification of the vault worker: "Securing private items", N of M, a
 * determinate bar. Veil never asks for the notification permission (decision D6): when it is off
 * the foreground service still runs, only the notification is hidden.
 */
internal class VaultNotifications(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    fun build(done: Int, total: Int, restoring: Boolean = false): Notification {
        ensureChannel()
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(ComponentName(context.packageName, MAIN_ACTIVITY))
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
                ),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(context, VAULT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vault_notification)
            .setContentTitle(
                context.getString(
                    if (restoring) {
                        R.string.vault_restore_notification_title
                    } else {
                        R.string.vault_notification_title
                    },
                ),
            )
            .setContentText(context.getString(R.string.vault_notification_progress, done, total))
            .setProgress(total, done, false)
            .setOngoing(true)
            // "Securing private items 3 of 5" must not show on the lock screen.
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .build()
    }

    /** Same id as the foreground notification: updates it in place. */
    fun update(done: Int, total: Int, restoring: Boolean = false) =
        manager.notify(VAULT_NOTIFICATION_ID, build(done, total, restoring))

    private fun ensureChannel() {
        val channel = NotificationChannel(
            VAULT_CHANNEL_ID,
            context.getString(R.string.vault_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.vault_channel_description)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }
        manager.createNotificationChannel(channel)
    }
}
