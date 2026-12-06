package io.github.inoshmatheesha.melodix.update

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import io.github.inoshmatheesha.melodix.MainActivity
import io.github.inoshmatheesha.melodix.R
import io.github.inoshmatheesha.melodix.core.data.update.AppRelease
import io.github.inoshmatheesha.melodix.core.player.R as PlayerR

/**
 * The "new version" notification. Tapping it opens Melodix on Settings > Updates.
 * Only posted when the user lets Melodix send notifications.
 */
object UpdateNotifier {

    /** MainActivity opens the Updates page when it is started with this action. */
    const val ACTION_OPEN_UPDATES = "io.github.inoshmatheesha.melodix.OPEN_UPDATES"

    private const val CHANNEL = "updates"
    private const val ID = 4201

    /** Posts the notification for [release]. False if notifications are off. */
    fun show(context: Context, release: AppRelease): Boolean {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return false
        createChannel(context)
        val open = Intent(context, MainActivity::class.java)
            .setAction(ACTION_OPEN_UPDATES)
            // Reuses Melodix when it is already open, instead of starting a second copy.
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val tap = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(PlayerR.drawable.ic_stat_melodix)
            .setColor(ACCENT)
            .setContentTitle(context.getString(R.string.update_notification_title, release.version))
            .setContentText(context.getString(R.string.update_notification_text))
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .build()
        return runCatching { manager.notify(ID, notification) }.isSuccess
    }

    /** Takes the notification away (Melodix has been updated, or the update is open). */
    fun clear(context: Context) = NotificationManagerCompat.from(context).cancel(ID)

    private fun createChannel(context: Context) {
        val channel = NotificationChannel(CHANNEL, context.getString(R.string.update_channel_name), NotificationManager.IMPORTANCE_DEFAULT)
            .apply { description = context.getString(R.string.update_channel_description) }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    /** The logo's blue (colors.xml melodix_logo), for the small icon's tint. */
    private const val ACCENT = 0xFF2161B8.toInt()
}
