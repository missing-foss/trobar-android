// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "OtherAppPlays"

/** The App API level from which POST /api/device/plays takes a play by its
 * metadata (artist, title, album, source) for music another app played. */
const val APP_API_PLAYS_BY_METADATA = 8

/** What the server accepts in one request: at most 500 plays, and no text
 * longer than 512 characters (a longer one refuses the whole request, so the
 * phone shortens it). */
object PlaysWire {
    const val MAX_BATCH = 500
    const val TEXT_MAX = 512

    fun clip(text: String): String = if (text.length <= TEXT_MAX) text else text.take(TEXT_MAX)

    fun toJson(p: OtherAppPlay): JSONObject = JSONObject()
        .put("artist", clip(p.artist))
        .put("title", clip(p.title))
        .put("played_at", p.playedAt)
        .also { o ->
            p.album?.takeIf { it.isNotBlank() }?.let { o.put("album", clip(it)) }
            if (p.source.isNotBlank()) o.put("source", clip(p.source))
        }

    fun fromJson(o: JSONObject): OtherAppPlay? {
        val artist = o.optString("artist")
        val title = o.optString("title")
        if (artist.isBlank() || title.isBlank() || !o.has("played_at")) return null
        return OtherAppPlay(artist, title, o.optString("album").ifBlank { null }, o.optString("source"), o.optLong("played_at"))
    }
}

/**
 * Plays waiting to be sent, one JSON object per line in the app's own
 * storage, oldest first. Kept across restarts and while the server is
 * unreachable; at most [cap] are kept, the oldest dropped first, so a phone
 * that never reaches its server doesn't fill up.
 *
 * Every instance on the same file shares one lock, so the listener adding a
 * play and a flush dropping sent ones never undo each other's write.
 */
class OtherAppPlayQueue(private val file: File, private val cap: Int = CAP) {
    private val lock: Any = LOCKS.getOrPut(file.absolutePath) { Any() }

    fun add(play: OtherAppPlay) = synchronized(lock) {
        val lines = read() + PlaysWire.toJson(play).toString()
        write(lines.takeLast(cap))
    }

    /** The oldest [n] lines and the plays in them, to [drop] once sent (an
     * unreadable line is skipped and dropped with them). */
    fun peek(n: Int): Batch = synchronized(lock) {
        read().take(n).let { lines -> Batch(lines.mapNotNull { parse(it) }, lines) }
    }

    class Batch(val plays: List<OtherAppPlay>, internal val raw: List<String>) {
        val lines: Int get() = raw.size
    }

    /** Removes the lines [batch] was read from, wherever they now are: one
     * the cap has already dropped stays gone, and a play added meanwhile
     * stays queued. */
    fun drop(batch: Batch) = synchronized(lock) {
        val left = read().toMutableList()
        batch.raw.forEach { left.remove(it) }
        write(left)
    }

    fun size(): Int = synchronized(lock) { read().size }

    fun clear() = synchronized(lock) { write(emptyList()) }

    private fun parse(line: String): OtherAppPlay? =
        runCatching { PlaysWire.fromJson(JSONObject(line)) }.getOrNull()

    private fun read(): List<String> =
        if (file.exists()) file.readLines().filter { it.isNotBlank() } else emptyList()

    private fun write(lines: List<String>) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(if (lines.isEmpty()) "" else lines.joinToString("\n", postfix = "\n"))
        if (!tmp.renameTo(file)) {
            file.writeText(tmp.readText())
            tmp.delete()
        }
    }

    companion object {
        const val CAP = 5_000
        private const val FILE = "other_app_plays.jsonl"
        private val LOCKS = ConcurrentHashMap<String, Any>()

        fun of(context: Context) = OtherAppPlayQueue(File(context.applicationContext.filesDir, FILE))
    }
}

/** Sends the queued plays to the paired server as this phone. */
object OtherAppPlaySender {
    /** One flush at a time, whichever worker runs it, so two never send
     * and drop the same batch. */
    private val flushing = Mutex()

    /** The call that sends one batch; a seam for tests. */
    var post: (Context, Prefs.Pairing, List<OtherAppPlay>) -> Unit = { context, pairing, plays ->
        ApiClient(context, pairing.serverUrl, pairing.token).postPlays(plays)
    }

    /**
     * Sends what is queued, oldest first, in batches the server accepts.
     * Nothing is sent to a server below [APP_API_PLAYS_BY_METADATA]: the
     * plays wait for it to be upgraded. A failed batch stays queued and the
     * rest wait for the next flush; the server ignores a play it already
     * has, so a batch sent twice counts once. A batch the server itself
     * refuses (a 400 with its JSON error) is sent again one play at a time, and only a play refused on its
     * own is dropped, so one bad play never holds back the rest. Returns how
     * many were sent.
     */
    suspend fun flush(
        context: Context,
        pairing: Prefs.Pairing,
        queue: OtherAppPlayQueue = OtherAppPlayQueue.of(context),
    ): Int = flushing.withLock { flushNow(context, pairing, queue) }

    private suspend fun flushNow(context: Context, pairing: Prefs.Pairing, queue: OtherAppPlayQueue): Int {
        if ((Prefs.appApi(context).first() ?: 0) < APP_API_PLAYS_BY_METADATA) return 0
        var sent = 0
        while (true) {
            val batch = queue.peek(PlaysWire.MAX_BATCH)
            if (batch.lines == 0) return sent
            val delivered = try {
                send(context, pairing, batch.plays)
            } catch (e: IOException) {
                Log.w(TAG, "other apps' plays not sent, kept for later: ${e.message}")
                return sent
            }
            queue.drop(batch)
            sent += delivered
        }
    }

    private fun send(context: Context, pairing: Prefs.Pairing, plays: List<OtherAppPlay>): Int {
        if (plays.isEmpty()) return 0
        try {
            post(context, pairing, plays)
            return plays.size
        } catch (e: PlaysRefusedException) {
            if (plays.size == 1) {
                Log.w(TAG, "a play the server refuses was dropped: ${e.message}")
                return 0
            }
        }
        var delivered = 0
        for (play in plays) {
            try {
                post(context, pairing, listOf(play))
                delivered++
            } catch (e: PlaysRefusedException) {
                Log.w(TAG, "a play the server refuses was dropped: ${e.message}")
            }
        }
        return delivered
    }
}
