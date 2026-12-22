// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.flow.first

/** Posts the server's new notifications as Android notifications, at the
 * end of a sync and never on a timer of its own. Each occurrence is posted
 * once; tapping one opens the server's page that fixes it in the browser. */
object ServerNotificationPoster {
    private const val TAG = "ServerNotifications"
    internal const val CHANNEL_ID = "server_notifications"

    /** The server's list, for [afterSync]; a seam for tests. */
    internal var fetch: (Context, Prefs.Pairing) -> ServerNotifications = { context, pairing ->
        AppApiNotificationsClient(context, pairing.serverUrl, pairing.token).notifications()
    }

    /** Best effort: an older server, no permission or no network posts
     * nothing and never fails the sync. Returns how many it posted. */
    suspend fun afterSync(context: Context, pairing: Prefs.Pairing): Int {
        if (!Prefs.serverNotificationsPosted(context).first()) return 0
        if ((Prefs.appApi(context).first() ?: 0) < APP_API_NOTIFICATIONS) return 0
        if (!notificationsEnabled(context)) return 0
        val current = try {
            fetch(context, pairing)
        } catch (e: Exception) {
            Log.w(TAG, "could not read the server's notifications: ${e.javaClass.simpleName}")
            return 0
        }
        val (toPost, remember) = notificationsToPost(current, Prefs.serverNotificationsSent(context))
        toPost.forEach { post(context, pairing.serverUrl, it) }
        Prefs.setServerNotificationsSent(context, remember)
        return toPost.size
    }

    private fun post(context: Context, serverUrl: String, n: ServerNotification) {
        val texts = AppLanguage.wrap(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, texts.getString(R.string.notification_channel_server),
                    NotificationManager.IMPORTANCE_DEFAULT),
            )
        }
        val open = Intent(Intent.ACTION_VIEW, Uri.parse(serverPageUrl(serverUrl, n.url)))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Above 2^30: never one of the sync's own ids (1001, 1002).
        val id = (n.id.hashCode() and 0x3FFFFFFF) or 0x40000000
        val tap = PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(n.title)
            .apply { if (n.detail.isNotEmpty()) setContentText(n.detail).setStyle(NotificationCompat.BigTextStyle().bigText(n.detail)) }
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(id, notification)
        } catch (_: SecurityException) {
            // The permission went away between the check and now.
        }
    }
}
