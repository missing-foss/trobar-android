// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.content.Context
import org.json.JSONObject

/** The level from which the server says where this account's plays go:
 * whether it keeps them, and which services they are sent to. */
const val APP_API_WHERE_PLAYS_GO = 10

/** The level from which the app can switch them: keeping plays, and each
 * service whose account is set up. */
const val APP_API_SWITCH_PLAYS = 11

/** The services in the order the screen lists them. */
val PLAY_SERVICES = listOf("listenbrainz", "maloja", "lastfm")

/** One service plays can be sent to: [on] when they go there, [ready] when
 * its account is set up, [error] the last send's error code or null. */
data class PlayService(val name: String, val on: Boolean, val ready: Boolean, val error: String?)

/** Where the account's plays go. Without [keep], the server stores none. */
data class WherePlaysGo(val keep: Boolean, val services: List<PlayService>)

/** Where this account's plays go, from the App API. Same conventions as
 * [AppApiClient]: blocking, org.json, the same error mapping. */
class AppApiPlaysClient(context: Context, serverUrl: String, token: String) {
    private val http = AppApiHttp(context, serverUrl, token)

    /** GET /api/app/plays, from [APP_API_WHERE_PLAYS_GO]. */
    fun wherePlaysGo(): WherePlaysGo = parse(JSONObject(http.get(http.url("plays"), "plays")))

    /** PATCH /api/app/plays, from [APP_API_SWITCH_PLAYS]: [keep] when given,
     * and [service] switched on or off. The server writes all of it or none
     * (a service not set up is a 409 with its own message) and answers
     * where plays go now. */
    fun switch(keep: Boolean? = null, service: Pair<String, Boolean>? = null): WherePlaysGo {
        val body = JSONObject()
        keep?.let { body.put("keep", it) }
        service?.let { (name, on) -> body.put("services", JSONObject().put(name, JSONObject().put("on", on))) }
        return parse(JSONObject(http.send("PATCH", http.url("plays"), body, "plays")))
    }

    private fun parse(json: JSONObject): WherePlaysGo {
        val services = json.optJSONObject("services") ?: JSONObject()
        return WherePlaysGo(
            keep = json.optBoolean("keep", false),
            services = PLAY_SERVICES.mapNotNull { key ->
                services.optJSONObject(key)?.let {
                    PlayService(key, it.optBoolean("on"), it.optBoolean("ready"), if (it.isNull("error")) null else it.optString("error"))
                }
            },
        )
    }
}
