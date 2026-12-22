// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId

/** One of the server's notifications, as the App API gives it: words
 * already in the app's language, and the server page that fixes it. */
data class ServerNotification(
    val key: String,
    val instance: String,
    /** "error", "warning" or "info". */
    val severity: String,
    val title: String,
    val detail: String,
    /** A path on the server ("/#/profile"), for the browser. */
    val url: String,
) {
    /** What identifies this occurrence: a dismissal names it, and the app
     * posts each one as an Android notification once. */
    val id: String get() = "$key|$instance"
}

/** The account's own notifications, and for an admin the server-wide
 * group ([server] is empty for a member). */
data class ServerNotifications(val mine: List<ServerNotification>, val server: List<ServerNotification>) {
    val all: List<ServerNotification> get() = mine + server

    companion object {
        val NONE = ServerNotifications(emptyList(), emptyList())
    }
}

internal fun parseServerNotifications(json: String): ServerNotifications {
    val o = JSONObject(json)
    fun list(name: String): List<ServerNotification> {
        val a = o.optJSONArray(name) ?: JSONArray()
        return List(a.length()) { i ->
            val n = a.getJSONObject(i)
            ServerNotification(
                key = n.getString("key"), instance = n.getString("instance"),
                severity = n.optString("severity", "info"), title = n.optString("title"),
                detail = n.optString("detail"), url = n.optString("url", "/"),
            )
        }
    }
    return ServerNotifications(list("mine"), list("server"))
}

/** The notifications routes of the App API (level [APP_API_NOTIFICATIONS]). */
class AppApiNotificationsClient(context: Context, serverUrl: String, token: String) {
    private val http = AppApiHttp(context, serverUrl, token)

    /** The list as the web bell shows it, times in [zone]. */
    fun notifications(zone: String = ZoneId.systemDefault().id): ServerNotifications =
        parseServerNotifications(http.get(http.url("notifications", query = mapOf("tz" to zone)), "notifications"))

    /** Hides it here and on the web bell, until its problem comes back. */
    fun dismiss(n: ServerNotification) {
        http.send("POST", http.url("notifications", "dismiss"),
            JSONObject().put("key", n.key).put("instance", n.instance), "dismiss a notification")
    }
}

/** Which notifications to post now, and what to remember as posted: each
 * occurrence once, never again while the server still lists it. What the
 * server no longer lists is forgotten, so a problem that clears and comes
 * back (a new instance) is posted again, and the set stays small. */
fun notificationsToPost(current: ServerNotifications, posted: Set<String>): Pair<List<ServerNotification>, Set<String>> {
    val now = current.all
    return now.filter { it.id !in posted } to now.map { it.id }.toSet()
}

/** The browser address of a notification's page on [serverUrl]. */
fun serverPageUrl(serverUrl: String, path: String): String =
    serverUrl.trimEnd('/') + "/" + path.trimStart('/')
