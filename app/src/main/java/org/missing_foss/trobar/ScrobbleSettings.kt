// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONObject

/** An app seen playing: when it last played (Unix ms) and how many of its
 * plays went into the queue. */
data class SeenApp(val packageName: String, val lastPlayedMs: Long, val sent: Int)

/**
 * The person's choices for scrobbling other apps: which apps are on (each
 * starts off), "Music only" (on by default), the share of a track that
 * makes a play (70 % by default), and the apps seen playing.
 * Only the package name and two numbers are kept per app; nothing about
 * what it played.
 */
object ScrobbleSettings {
    private val APPS_ON = stringSetPreferencesKey("scrobble_apps_on")
    private val MUSIC_ONLY = booleanPreferencesKey("scrobble_music_only")
    private val SEEN = stringPreferencesKey("scrobble_seen")
    private val PERCENT = intPreferencesKey("scrobble_percent")

    fun appsOn(context: Context): Flow<Set<String>> = context.dataStore.data.map { it[APPS_ON] ?: emptySet() }

    suspend fun setAppOn(context: Context, packageName: String, on: Boolean) {
        context.editPrefs {
            val now = it[APPS_ON] ?: emptySet()
            it[APPS_ON] = if (on) now + packageName else now - packageName
        }
    }

    fun musicOnly(context: Context): Flow<Boolean> = context.dataStore.data.map { it[MUSIC_ONLY] ?: true }

    suspend fun setMusicOnly(context: Context, on: Boolean) {
        context.editPrefs { it[MUSIC_ONLY] = on }
    }

    /** The share of a track, in percent, that makes a play; always one of
     * [ScrobbleRule.PERCENTS]. */
    fun percent(context: Context): Flow<Int> =
        context.dataStore.data.map { ScrobbleRule.validPercent(it[PERCENT]) }

    suspend fun setPercent(context: Context, percent: Int) {
        context.editPrefs { it[PERCENT] = ScrobbleRule.validPercent(percent) }
    }

    /** The apps seen playing, most recent first. */
    fun seen(context: Context): Flow<List<SeenApp>> =
        context.dataStore.data.map { prefs -> parse(prefs[SEEN]).values.sortedByDescending { it.lastPlayedMs } }

    /** [packageName] is playing now; [counted] when one of its plays went
     * into the queue. */
    suspend fun noteSeen(context: Context, packageName: String, nowMs: Long, counted: Boolean = false) {
        context.editPrefs {
            val all = parse(it[SEEN])
            val old = all[packageName]
            all[packageName] = SeenApp(packageName, nowMs, (old?.sent ?: 0) + if (counted) 1 else 0)
            it[SEEN] = format(all)
        }
    }

    /** Forgets every choice and every app seen. */
    suspend fun clear(context: Context) {
        context.editPrefs {
            it.remove(APPS_ON)
            it.remove(MUSIC_ONLY)
            it.remove(PERCENT)
            it.remove(SEEN)
        }
    }

    private fun parse(text: String?): MutableMap<String, SeenApp> {
        val out = mutableMapOf<String, SeenApp>()
        val o = text?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return out
        for (name in o.keys()) {
            val app = o.optJSONObject(name) ?: continue
            out[name] = SeenApp(name, app.optLong("last"), app.optInt("sent"))
        }
        return out
    }

    private fun format(all: Map<String, SeenApp>): String = JSONObject().also { o ->
        all.values.forEach { o.put(it.packageName, JSONObject().put("last", it.lastPlayedMs).put("sent", it.sent)) }
    }.toString()
}
