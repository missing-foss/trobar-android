// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.content.Context
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.asContextElement
import org.json.JSONException
import org.json.JSONObject

/** The server's answer to one read, and when it was read. */
data class SavedAnswer(val readAt: Long, val body: String)

/** The last answer to every App API read, on disk, so a screen can show
 * what it last read when the server can't be reached: the music is on the
 * phone whether the server answers or not. One place for every read, in
 * front of every screen alike.
 *
 * An answer belongs to one pairing: another server's, or another token's
 * on the same server, is never served as this one's, and unpairing deletes
 * them all. Best-effort both ways: an answer that can't be written or read
 * is no answer, and the read fails as it would have. */
internal class OfflineAnswers(context: Context, serverUrl: String, token: String) {
    private val dir = dirIn(context)
    private val owner = sha256("$serverUrl\n$token")

    fun write(key: String, body: String, readAt: Long) {
        try {
            dir.mkdirs()
            val file = fileFor(key)
            val isNew = !file.exists()
            // Whole or not at all: a reader never sees half an answer.
            val tmp = File(dir, file.name + ".tmp-" + Thread.currentThread().id)
            tmp.writeText(JSONObject().put("owner", owner).put("read_at", readAt).put("body", body).toString())
            if (!tmp.renameTo(file)) tmp.delete()
            if (isNew) prune()
        } catch (ignored: IOException) {
            // What is on screen is fine; only the offline copy is older.
        }
    }

    fun read(key: String): SavedAnswer? = try {
        val json = JSONObject(fileFor(key).readText())
        if (json.optString("owner") == owner) SavedAnswer(json.getLong("read_at"), json.getString("body")) else null
    } catch (ignored: IOException) {
        null
    } catch (ignored: JSONException) {
        null
    }

    /** Every artist and album page opened is a read of its own: past
     * [MAX_ANSWERS], the answers read longest ago go first. */
    private fun prune() {
        val files = dir.listFiles()?.filter { !it.name.contains(".tmp-") } ?: return
        if (files.size <= MAX_ANSWERS) return
        files.sortedBy { it.lastModified() }.take(files.size - MAX_ANSWERS).forEach { it.delete() }
    }

    private fun fileFor(key: String) = File(dir, sha256(key))

    companion object {
        private const val DIR = "offline_answers"

        /** The Library's own copy before every read had one; deleted with them. */
        private const val OLD_LIBRARY_FILE = "library_artists.json"

        internal const val MAX_ANSWERS = 2000

        private fun dirIn(context: Context) = File(context.applicationContext.filesDir, DIR)

        private fun sha256(s: String) =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

        /** Unpairing: the answers belong to the server this phone has left. */
        fun clear(context: Context) {
            dirIn(context).deleteRecursively()
            File(context.applicationContext.filesDir, OLD_LIBRARY_FILE).delete()
        }
    }
}

/** One screen's load, and how old the oldest saved answer it was given is.
 * Only reads made inside [context] fall back to a saved answer; everywhere
 * else -- the sync, the server probe, the background notices -- a server
 * that can't be reached fails as it always did, so nothing decides on an
 * old answer without showing that it is one. */
class OfflineReads {
    private val lock = Any()
    private var oldest: Long? = null

    /** When the oldest saved answer this load was given was read from the
     * server; null while every answer came from the server itself. */
    val oldestCopy: Long? get() = synchronized(lock) { oldest }

    internal fun served(readAt: Long) = synchronized(lock) {
        oldest = oldest?.let { minOf(it, readAt) } ?: readAt
    }

    /** Reads made in this context may be answered from the phone's copy.
     * Carried into every child coroutine and onto every thread it resumes on. */
    fun context(): CoroutineContext = CURRENT.asContextElement(this)

    internal companion object {
        private val CURRENT = ThreadLocal<OfflineReads?>()

        fun current(): OfflineReads? = CURRENT.get()
    }
}
