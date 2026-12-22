// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import kotlinx.coroutines.flow.first
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import androidx.work.workDataOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * A track the server believes is on the phone but isn't in the folder: what
 * each missing-file behaviour does with it, and the result says which are
 * still missing once a resync has tried. Sync now under "ask" stops before
 * anything else to ask about it first.
 */
@RunWith(AndroidJUnit4::class)
class MissingResyncTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val content = ByteArray(10) { it.toByte() }
    private val path = "A/B/01 - T.flac"
    private lateinit var server: MockWebServer
    private lateinit var tempDir: File
    @Volatile private var pending = false
    // The track was delivered under another name than a new delivery gets
    // now (a naming rule changed since): listed under that name while held,
    // under the new one, with the old as `replaces`, once pending.
    @Volatile private var deliveredAs: String? = null
    // The server lists the track as no longer on it.
    @Volatile private var goneListed = false
    // What the file route answers: 200 with the file, or an error code.
    @Volatile private var fileCode = 200
    private val fileRequests = java.util.concurrent.atomic.AtomicInteger(0)
    private val resolved = ConcurrentLinkedQueue<String>()
    private val paths = ConcurrentLinkedQueue<String>()

    @Before
    fun setUp() {
        tempDir = File(context.cacheDir, "missing_resync_${System.nanoTime()}").apply { mkdirs() }
        server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val p = request.path ?: ""
                    paths.add(p)
                    val track = """{"track_id": 1, "relative_path": "$path", "size": 10}"""
                    val old = deliveredAs
                    val held = if (old == null) track else """{"track_id": 1, "relative_path": "$old", "size": 10}"""
                    val queued = if (old == null) track
                        else """{"track_id": 1, "relative_path": "$path", "size": 10, "replaces": "$old"}"""
                    return when {
                        p.startsWith("/api/device/changes") -> MockResponse().setBody(
                            if (pending) """{"to_download": [$queued], "to_delete": [], "downloaded": [], "playlists": []}"""
                            else """{"to_download": [], "to_delete": [], "downloaded": [$held], "playlists": []""" +
                                (if (goneListed) """, "gone": [{"track_id": 1, "relative_path": "$path"}]}""" else "}"))
                        p.startsWith("/api/device/missing-tracks") -> {
                            val body = request.body.readUtf8()
                            resolved.add(body)
                            if (body.contains("\"redownload\":[1]")) pending = true
                            MockResponse().setBody("""{"status": "ok"}""")
                        }
                        p.startsWith("/api/device/file/1") ->
                            if (fileRequests.incrementAndGet() > 0 && fileCode == 200) MockResponse().setBody(Buffer().write(content)) else MockResponse().setResponseCode(fileCode)
                        p.startsWith("/api/device/ack") -> { pending = false; MockResponse().setBody("{}") }
                        else -> MockResponse().setBody("{}")
                    }
                }
            }
            start()
        }
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    private val progress = java.util.concurrent.ConcurrentLinkedQueue<SyncProgress>()

    private fun run(behavior: String): SyncResult = runBlocking {
        val api = ApiClient(context, server.url("/").toString().trimEnd('/'), "t0k")
        SyncEngine.runIn(context, api, Uri.fromFile(tempDir), missingFileBehavior = behavior) { progress.add(it) }
    }

    @Test
    fun resyncedAndBackOnDiskIsNotStillMissing() {
        val result = run(Prefs.MISSING_ALWAYS_RESYNC)
        assertEquals(listOf("""{"redownload":[1],"exclude":[]}"""), resolved.toList())
        assertEquals(1, result.downloaded)
        assertTrue("the file is back", File(tempDir, path).isFile)
        assertEquals(emptyList<TrackRef>(), result.stillMissing)
    }

    /** Missing under the name it was delivered under, downloaded again
     * under the name a new delivery gets: back on disk, so not still
     * missing. */
    @Test
    fun resyncedUnderANewNameIsNotStillMissing() {
        deliveredAs = "A/B/CD1-01 - T.flac"
        val result = run(Prefs.MISSING_ALWAYS_RESYNC)
        assertEquals(1, result.downloaded)
        assertTrue("the file is back under its new name", File(tempDir, path).isFile)
        assertEquals(emptyList<TrackRef>(), result.stillMissing)
    }

    /** One that couldn't be downloaded again is listed under the name it
     * would have now, the one Show which should give. */
    @Test
    fun resyncedUnderANewNameButNotDownloadedIsStillMissingUnderTheNewName() {
        deliveredAs = "A/B/CD1-01 - T.flac"
        fileCode = 500
        val result = run(Prefs.MISSING_ALWAYS_RESYNC)
        assertEquals(listOf(path), result.stillMissing.map { it.relativePath })
    }

    @Test
    fun aTrackTheServerListsAsGoneIsHeldWhenItsCopyIsHere() {
        goneListed = true
        File(tempDir, path).apply { parentFile!!.mkdirs(); writeBytes(content) }
        val result = run(Prefs.MISSING_ALWAYS_RESYNC)
        assertEquals(listOf(TrackDeleteRef(1, path)), result.goneHeld)
        assertEquals(emptyList<TrackDeleteRef>(), result.goneNoCopy)
        assertTrue("the copy stays", File(tempDir, path).isFile)
    }

    @Test
    fun aGoneTrackWithNoCopyIsNeverAskedForAgain() {
        goneListed = true
        val result = run(Prefs.MISSING_ALWAYS_RESYNC)
        assertEquals(listOf(TrackDeleteRef(1, path)), result.goneNoCopy)
        assertEquals("no redownload asked", emptyList<String>(), resolved.toList())
        assertEquals(emptyList<TrackRef>(), result.missingTracks + result.stillMissing)
    }

    @Test
    fun resyncedButNotDownloadedIsStillMissing() {
        fileCode = 500
        val result = run(Prefs.MISSING_ALWAYS_RESYNC)
        assertEquals(listOf(path), result.stillMissing.map { it.relativePath })
        assertEquals(emptyList<TrackRef>(), result.missingTracks)
        assertEquals(1, result.failed)
    }

    /** A download that answers 404: the file left the server. Said as no
     * longer on the server, with no copy here, and not as a failure or as
     * still missing. */
    @Test
    fun aDownloadThatGetsA404IsNoLongerOnTheServerNotAFailure() {
        fileCode = 404
        val result = run(Prefs.MISSING_ALWAYS_RESYNC)
        assertEquals(listOf(TrackDeleteRef(1, path)), result.goneNoCopy)
        assertEquals(emptyList<TrackDeleteRef>(), result.goneHeld)
        assertEquals(0, result.failed)
        assertEquals(emptyList<TrackRef>(), result.stillMissing)
        assertEquals("a 404 isn't retried", 1, fileRequests.get())
    }

    /** The stored list is what waits for an answer: those left alone under
     * "ask". One downloaded again that still isn't there is pending on the
     * server, which retries it, so it is not asked about. */
    @Test
    fun onlyWhatWasLeftAloneWaitsForAnAnswer() {
        try {
            runBlocking { SyncWorker.storeMissing(context, run(Prefs.MISSING_ASK)) }
            assertEquals(listOf(path), parsePendingMissing(runBlocking { Prefs.pendingMissingTracks(context).first() }).map { it.relativePath })
            fileCode = 500
            val failed = run(Prefs.MISSING_ALWAYS_RESYNC)
            assertEquals(listOf(path), failed.stillMissing.map { it.relativePath })
            runBlocking { SyncWorker.storeMissing(context, failed) }
            assertEquals(null, runBlocking { Prefs.pendingMissingTracks(context).first() })
        } finally {
            runBlocking { Prefs.setPendingMissingTracks(context, null) }
        }
    }

    /** The notification's answer: every stored track, told to the server in
     * one request, and the list goes. */
    @Test
    fun theNotificationsAnswerCoversEveryStoredTrack() {
        val api = ApiClient(context, server.url("/").toString().trimEnd('/'), "t0k")
        try {
            runBlocking {
                SyncWorker.storeMissing(context, run(Prefs.MISSING_ASK))
                assertEquals(AnsweredMissing(again = false, trackIds = listOf(1L)),
                    SyncWorker.answerStoredMissing(context, api, again = false))
            }
            assertEquals(listOf("""{"redownload":[],"exclude":[1]}"""), resolved.toList())
            assertEquals(null, runBlocking { Prefs.pendingMissingTracks(context).first() })
            // Nothing stored: nothing to say.
            assertEquals(null, runBlocking { SyncWorker.answerStoredMissing(context, api, again = true) })
            assertEquals(1, resolved.size)
        } finally {
            runBlocking { Prefs.setPendingMissingTracks(context, null) }
        }
    }

    /** The notification's Download again: the track is downloaded in the
     * same sync the answer starts. */
    @Test
    fun downloadAgainFromTheNotificationDownloadsInTheSameRun() {
        val api = ApiClient(context, server.url("/").toString().trimEnd('/'), "t0k")
        try {
            // The run the notification's button starts, a manual one: it
            // tells the server first and then does not stop to ask.
            val step = runBlocking {
                SyncWorker.storeMissing(context, run(Prefs.MISSING_ASK))
                SyncWorker.answerThenMissingBehavior(context, api, Prefs.MISSING_ASK,
                    workDataOf(SyncWorker.KEY_IS_MANUAL to true, SyncWorker.KEY_ANSWER_MISSING to SyncWorker.ANSWER_AGAIN))
            }
            val behavior = step.behavior
            assertEquals(listOf("""{"redownload":[1],"exclude":[]}"""), resolved.toList())
            // Not even about a track deleted since the notification: the
            // button's sync runs at once instead of stopping on a question.
            assertEquals(Prefs.MISSING_ASK, behavior)
            val result = run(behavior)
            assertEquals(1, result.downloaded)
            assertTrue(File(tempDir, path).isFile)
            // What the confirmation then counts: the track it listed, downloaded.
            assertEquals(setOf(1L), result.downloadedIds)
            assertEquals("1 track downloaded again" to null, answerDoneText(context, step.answered!!, result))
        } finally {
            runBlocking { Prefs.setPendingMissingTracks(context, null) }
        }
    }

    @Test
    fun askLeavesThemAloneAndReportsThem() {
        val result = run(Prefs.MISSING_ASK)
        assertTrue("nothing resolved", resolved.isEmpty())
        assertEquals(listOf(path), result.missingTracks.map { it.relativePath })
        assertEquals(emptyList<TrackRef>(), result.stillMissing)
    }

    /** Sync now under "ask": the run stops before any download, delete or
     * answer to the server, and lists what it would have asked about. */
    @Test
    fun askFirstStopsBeforeAnythingAndListsThem() {
        val result = run(SyncEngine.MISSING_ASK_FIRST)
        assertTrue(result.waitsForAnswer)
        assertEquals(listOf(path), result.missingTracks.map { it.relativePath })
        assertTrue("nothing resolved", resolved.isEmpty())
        assertEquals("nothing downloaded", 0, fileRequests.get())
        assertEquals("only the changes were read", listOf("/api/device/changes"), paths.map { it.substringBefore('?') }.distinct())
    }

    /** Until it stops to ask, the run only says it is checking the phone's
     * files: nothing it reports reads as a sync under way. */
    @Test
    fun askFirstSaysItIsCheckingUntilItStops() {
        run(SyncEngine.MISSING_ASK_FIRST)
        assertEquals(listOf(SyncProgress(0, 0, checking = true)), progress.toList())
    }

    /** Once the check is done, the run's progress is no longer checking. */
    @Test
    fun aRunThatGoesOnLeavesTheCheckBehind() {
        pending = true
        run(SyncEngine.MISSING_ASK_FIRST)
        assertEquals(true, progress.first().checking)
        assertEquals(false, progress.last().checking)
    }

    /** With nothing deleted from the phone, Sync now under "ask" just syncs. */
    @Test
    fun askFirstWithNothingMissingSyncs() {
        pending = true
        val result = run(SyncEngine.MISSING_ASK_FIRST)
        assertEquals(false, result.waitsForAnswer)
        assertEquals(1, result.downloaded)
        assertTrue(File(tempDir, path).isFile)
    }

    private fun input(manual: Boolean, notNow: Boolean) =
        workDataOf(SyncWorker.KEY_IS_MANUAL to manual, SyncWorker.KEY_LEAVE_MISSING to notNow)

    @Test
    fun syncNowAsksFirstUnderAskUnlessNotNowWasSaid() {
        assertEquals(SyncEngine.MISSING_ASK_FIRST, SyncWorker.missingBehaviorFor(Prefs.MISSING_ASK, input(manual = true, notNow = false)))
        assertEquals(Prefs.MISSING_ASK, SyncWorker.missingBehaviorFor(Prefs.MISSING_ASK, input(manual = true, notNow = true)))
        assertEquals(Prefs.MISSING_ASK, SyncWorker.missingBehaviorFor(Prefs.MISSING_ASK, input(manual = false, notNow = false)))
        assertEquals(Prefs.MISSING_ALWAYS_EXCLUDE, SyncWorker.missingBehaviorFor(Prefs.MISSING_ALWAYS_EXCLUDE, input(manual = true, notNow = false)))
        assertEquals(Prefs.MISSING_ALWAYS_RESYNC, SyncWorker.missingBehaviorFor(Prefs.MISSING_ALWAYS_RESYNC, input(manual = true, notNow = false)))
        assertEquals(Prefs.MISSING_ALWAYS_RESYNC, SyncWorker.missingBehaviorFor(Prefs.MISSING_ALWAYS_RESYNC, input(manual = false, notNow = false)))
    }

    @Test
    fun notNowReachesTheWorkerThroughTheRequestsInputData() {
        val notNow = SyncWorker.manualRequest(Prefs.NETWORK_WIFI_ONLY, leaveMissing = true).build().workSpec.input
        val syncNow = SyncWorker.manualRequest(Prefs.NETWORK_WIFI_ONLY).build().workSpec.input
        assertEquals(Prefs.MISSING_ASK, SyncWorker.missingBehaviorFor(Prefs.MISSING_ASK, notNow))
        assertEquals(SyncEngine.MISSING_ASK_FIRST, SyncWorker.missingBehaviorFor(Prefs.MISSING_ASK, syncNow))
    }

    @Test
    fun notNowStaysWithAWaitingSyncWhenTheNetworkSettingChanges() {
        fun waiting(vararg tags: String) = WorkInfo(UUID.randomUUID(), WorkInfo.State.ENQUEUED, tags.toSet())
        val notNow = waiting(SyncWorker.KEY_LEAVE_MISSING)
        val updated = SyncWorker.updatedRequest(notNow, Prefs.NETWORK_ANY)
        assertEquals(notNow.id, updated.id)
        assertEquals(Prefs.MISSING_ASK, SyncWorker.missingBehaviorFor(Prefs.MISSING_ASK, updated.workSpec.input))
        val syncNow = SyncWorker.updatedRequest(waiting(), Prefs.NETWORK_ANY)
        assertEquals(SyncEngine.MISSING_ASK_FIRST, SyncWorker.missingBehaviorFor(Prefs.MISSING_ASK, syncNow.workSpec.input))
    }

    @Test
    fun syncNowAfterNotNowIsEnqueuedLeavingThemAlone() = runBlocking {
        val work = WorkManager.getInstance(context)
        try {
            SyncWorker.triggerManualSync(context, leaveMissing = true)
            val tags = work.getWorkInfosForUniqueWork(SyncWorker.MANUAL_WORK_NAME).get().single().tags
            assertTrue(SyncWorker.KEY_LEAVE_MISSING in tags)
            SyncWorker.triggerManualSync(context)
            val again = work.getWorkInfosForUniqueWork(SyncWorker.MANUAL_WORK_NAME).get().single().tags
            assertTrue(SyncWorker.KEY_LEAVE_MISSING !in again)
        } finally {
            work.cancelUniqueWork(SyncWorker.MANUAL_WORK_NAME).result.get()
        }
    }
}
