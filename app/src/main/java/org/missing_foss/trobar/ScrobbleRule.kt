// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * When another app's playback counts as a play ("scrobble"), from what its
 * media session says about the item. Plain Kotlin, no Android types, so the
 * rule is unit-tested on the JVM; the session listener feeds it.
 *
 * The rule: an item counts once it has played for the chosen share of its
 * length (70 % unless the person picks another), whatever that length, and an
 * item shorter than 30 seconds never counts. An item whose length the player
 * doesn't give counts after four minutes. Time paused, or spent on another
 * item, doesn't add up.
 */

/** What a player's media session says about the item it is playing. */
data class SessionItem(
    val artist: String,
    val title: String,
    val album: String? = null,
    /** Milliseconds; null or <= 0 when the player doesn't give it. */
    val durationMs: Long? = null,
    /** The type the player declares (Media3's EXTRAS_KEY_MEDIA_TYPE_COMPAT); null when absent. */
    val mediaType: Long? = null,
    val genre: String? = null,
)

/** A play to send: who and what, and when it started (Unix seconds). */
data class OtherAppPlay(
    val artist: String,
    val title: String,
    val album: String?,
    val source: String,
    val playedAt: Long,
)

object ScrobbleRule {
    const val MIN_LENGTH_MS = 30_000L
    /** How long an item whose length the player doesn't give must play. */
    const val NO_LENGTH_MS = 4 * 60_000L

    /** The shares of the track a person can choose, in percent. */
    val PERCENTS = listOf(50, 60, 70, 80, 90)
    const val DEFAULT_PERCENT = 70
    private const val PERCENT_WHOLE = 100

    /** [percent] if it is one of [PERCENTS], else the default. */
    fun validPercent(percent: Int?): Int = percent?.takeIf { it in PERCENTS } ?: DEFAULT_PERCENT

    /** Media3's MediaMetadata.MEDIA_TYPE_MUSIC. Every other declared type
     * (audiobooks, podcasts, radio, news, ...) is not music. 0 is
     * MEDIA_TYPE_MIXED, which says nothing, so it is read as no type. */
    const val MEDIA_TYPE_MUSIC = 1L
    private const val MEDIA_TYPE_MIXED = 0L

    /** Genres that mean spoken word, compared ignoring case. */
    private val SPOKEN_GENRES = setOf("podcast", "podcasts", "audiobook", "audiobooks", "spoken word", "spoken")

    /** "Music only": first the type the player declares, then the genre
     * tag; when neither says anything, it counts as music. No length rule:
     * a long track is music unless something says it isn't. */
    fun isMusic(item: SessionItem): Boolean {
        val type = item.mediaType
        if (type != null && type != MEDIA_TYPE_MIXED) return type == MEDIA_TYPE_MUSIC
        val genre = item.genre?.trim()?.lowercase()
        return genre.isNullOrEmpty() || genre !in SPOKEN_GENRES
    }

    /** How long an item must play before it counts, at [percent] of its
     * length; null when it never can. */
    fun needed(durationMs: Long?, percent: Int = DEFAULT_PERCENT): Long? {
        if (durationMs == null || durationMs <= 0) return NO_LENGTH_MS
        if (durationMs < MIN_LENGTH_MS) return null
        return durationMs * validPercent(percent) / PERCENT_WHOLE
    }
}

/**
 * One player's session, followed over time: which item is on, how long it
 * has actually played, and whether it already counted. Not thread-safe: the
 * listener calls it from one thread. [now] is wall-clock milliseconds.
 */
private const val RESTART_MS = 5_000L
private const val MS_PER_SECOND = 1000L

class PlayTracker(
    private val source: String,
    private val musicOnly: () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
    /** The share of the track that counts, read on every check. */
    private val percent: () -> Int = { ScrobbleRule.DEFAULT_PERCENT },
) {
    private var item: SessionItem? = null
    private var startedAt = 0L
    private var playedMs = 0L
    private var playingSince: Long? = null
    private var counted = false

    /** The player shows [next] (null: nothing). The same item again only
     * updates playing or paused; a different one starts over. */
    fun onItem(next: SessionItem?, playing: Boolean) {
        if (next == item && next != null) {
            onPlaying(playing)
            return
        }
        item = next
        startedAt = now()
        playedMs = 0L
        counted = false
        playingSince = if (playing && next != null) now() else null
    }

    /** Where the player is in the item. Back near the start after the item
     * counted (repeat, or played again) is a new play of the same item. */
    fun onPosition(positionMs: Long, playing: Boolean) {
        if (counted && item != null && positionMs in 0 until RESTART_MS) {
            val same = item
            item = null
            onItem(same, playing)
        }
    }

    /** Playing or paused (buffering and stopped count as paused). */
    fun onPlaying(playing: Boolean) {
        val since = playingSince
        if (playing && since == null && item != null) playingSince = now()
        if (!playing && since != null) {
            playedMs += now() - since
            playingSince = null
        }
    }

    /** A play once the current item has played long enough, at most once
     * per item; null otherwise. Call on every session change and on a timer
     * while playing. */
    fun tick(): OtherAppPlay? {
        val it = item?.takeUnless { counted } ?: return null
        val needed = ScrobbleRule.needed(it.durationMs, percent())
        val played = playedMs + (playingSince?.let { since -> now() - since } ?: 0L)
        val counts = needed != null && played >= needed && (!musicOnly() || ScrobbleRule.isMusic(it))
        if (!counts) return null
        counted = true
        return OtherAppPlay(it.artist, it.title, it.album, source, startedAt / MS_PER_SECOND)
    }
}

/**
 * The person's "Music only" and share, as the listener's trackers read them.
 * [follow] keeps both current from their settings for as long as its scope
 * lives; every tracker from [tracker] reads them on each check, so a change
 * reaches the plays already under way.
 */
class TrackerSettings(private val now: () -> Long = System::currentTimeMillis) {
    @Volatile private var musicOnly = true
    @Volatile private var percent = ScrobbleRule.DEFAULT_PERCENT

    fun follow(scope: CoroutineScope, musicOnly: Flow<Boolean>, percent: Flow<Int>) {
        scope.launch { musicOnly.collect { this@TrackerSettings.musicOnly = it } }
        scope.launch { percent.collect { this@TrackerSettings.percent = it } }
    }

    fun tracker(source: String) = PlayTracker(source, { musicOnly }, now, percent = { percent })
}
