// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * The worker itself, run as WorkManager runs it: a Sync now under "ask" that
 * finds a track deleted from the phone stops before anything else, stores the
 * list and opens the question. After Not now, the same run does not stop.
 */
@RunWith(AndroidJUnit4::class)
class SyncWorkerAskFirstTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val path = "A/B/01 - T.flac"
    private lateinit var server: MockWebServer
    private lateinit var tempDir: File
    private val paths = ConcurrentLinkedQueue<String>()

    @Before
    fun setUp(): Unit = runBlocking {
        tempDir = File(context.cacheDir, "worker_ask_${System.nanoTime()}").apply { mkdirs() }
        server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val p = request.path ?: ""
                    paths.add(p.substringBefore('?'))
                    // The server holds the track as delivered; the folder is empty.
                    return if (p.startsWith("/api/device/changes")) MockResponse().setBody(
                        """{"to_download": [], "to_delete": [], "playlists": [],""" +
                            """ "downloaded": [{"track_id": 1, "relative_path": "$path", "size": 10,""" +
                            """ "album": "B: Live", "album_artist": "A & Co"}]}""")
                    else MockResponse().setBody("{}")
                }
            }
            start()
        }
        Prefs.setPairing(context, server.url("/").toString().trimEnd('/'), "t0k")
        Prefs.setTreeUri(context, Uri.fromFile(tempDir).toString())
        Prefs.setMissingFileBehavior(context, Prefs.MISSING_ASK)
        Prefs.setPendingMissingTracks(context, null)
        Prefs.setMissingQuestion(context, null)
    }

    @After
    fun tearDown(): Unit = runBlocking {
        Prefs.setMissingQuestion(context, null)
        Prefs.setPendingMissingTracks(context, null)
        Prefs.clearTreeUri(context)
        Prefs.clearPairing(context)
        server.shutdown()
        tempDir.deleteRecursively()
    }

    private fun runWorker(leaveMissing: Boolean): ListenableWorker.Result = runBlocking {
        TestListenableWorkerBuilder<SyncWorker>(context)
            .setInputData(workDataOf(SyncWorker.KEY_IS_MANUAL to true, SyncWorker.KEY_LEAVE_MISSING to leaveMissing))
            .build()
            .doWork()
    }

    @Test
    fun syncNowStopsToAskAndOpensTheQuestion(): Unit = runBlocking {
        val result = runWorker(leaveMissing = false)

        assertTrue(result is ListenableWorker.Result.Success)
        assertEquals(1, result.outputData.getInt(SyncWorker.KEY_WAITS_FOR_ANSWER, 0))
        assertEquals("the question opens", Prefs.MISSING_FROM_SYNC_NOW, Prefs.missingQuestion(context).first())
        // Kept with the library's album, for the question to name it.
        assertEquals(listOf(MissingTrackInfo(1, path, "B: Live", "A & Co")),
            parsePendingMissing(Prefs.pendingMissingTracks(context).first()))
        // Stopped before anything else: only the changes were read, nothing
        // was reported back to the server.
        assertEquals(listOf("/api/device/changes"), paths.distinct())
    }

    /** The control: after Not now the run goes on past the check, so the
     * test above would see it if the worker did not stop. */
    @Test
    fun afterNotNowTheSameSyncDoesNotStop(): Unit = runBlocking {
        val result = runWorker(leaveMissing = true)

        assertFalse(result.outputData.keyValueMap.containsKey(SyncWorker.KEY_WAITS_FOR_ANSWER))
        assertNull("no question", Prefs.missingQuestion(context).first())
        assertTrue("the run went on past the changes", paths.distinct().size > 1)
    }
}
