// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Other apps' plays: kept on the phone, then sent in batches the server
 * takes, only to a server that takes them. Made-up plays only. */
@RunWith(AndroidJUnit4::class)
class OtherAppPlaysTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var server: MockWebServer
    private lateinit var file: File
    private lateinit var queue: OtherAppPlayQueue
    private val pairing get() = Prefs.Pairing(serverUrl = server.url("/").toString(), token = "test-token")
    private val originalPost = OtherAppPlaySender.post

    private fun play(n: Int, album: String? = "Piano Diaries") =
        OtherAppPlay("Aurelio Benedetti", "Etude $n", album, "Auxio", 1_764_900_000L + n)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        file = File(context.cacheDir, "other_app_plays_test.jsonl").also { it.delete() }
        queue = OtherAppPlayQueue(file, cap = 600)
        runBlocking { Prefs.setAppApi(context, APP_API_PLAYS_BY_METADATA) }
    }

    @After
    fun tearDown() {
        OtherAppPlaySender.post = originalPost
        server.shutdown()
        file.delete()
    }

    private companion object {
        const val WRITERS = 4
        const val PER_WRITER = 100
        const val WAIT_S = 10L
    }

    private fun stored(n: Int) = MockResponse().setResponseCode(200)
        .setBody("""{"enabled": true, "stored": $n, "duplicates": 0, "unknown": 0, "bad_time": 0, "outside_library": $n}""")

    @Test
    fun theQueueKeepsOrderAcrossInstancesAndDropsTheOldestPastItsCap() {
        repeat(3) { queue.add(play(it)) }
        assertEquals(listOf("Etude 0", "Etude 1", "Etude 2"), OtherAppPlayQueue(file).peek(10).plays.map { it.title })
        val small = OtherAppPlayQueue(file, cap = 3)
        small.add(play(3))
        assertEquals(listOf("Etude 1", "Etude 2", "Etude 3"), small.peek(10).plays.map { it.title })
        small.drop(small.peek(2))
        assertEquals(listOf("Etude 3"), small.peek(10).plays.map { it.title })
    }

    @Test
    fun anUnreadableLineIsSkippedAndDroppedWithItsBatch() {
        queue.add(play(0))
        file.appendText("not json\n")
        queue.add(play(1))
        val batch = queue.peek(10)
        assertEquals(listOf("Etude 0", "Etude 1"), batch.plays.map { it.title })
        assertEquals(3, batch.lines)
    }

    @Test
    fun playsAddedAtOnceThroughSeparateInstancesAreAllKept() {
        // The listener and every flush each take their own instance.
        val writers = (0 until WRITERS).map { w ->
            thread { repeat(PER_WRITER) { OtherAppPlayQueue(file, cap = 600).add(play(w * PER_WRITER + it)) } }
        }
        writers.forEach { it.join() }
        assertEquals(WRITERS * PER_WRITER, queue.size())
    }

    @Test
    fun aDropTakesOnlyTheLinesItsBatchWasReadFrom() {
        val small = OtherAppPlayQueue(file, cap = 3)
        repeat(3) { small.add(play(it)) }
        val batch = small.peek(3)
        // While that batch is sent, a new play pushes the oldest past the cap.
        small.add(play(3))
        small.drop(batch)
        assertEquals(listOf("Etude 3"), small.peek(10).plays.map { it.title })
    }

    @Test
    fun twoFlushesAtOnceNeitherSendTheSameBatchNorLoseAPlayAddedMeanwhile() {
        repeat(2) { queue.add(play(it)) }
        val entered = LinkedBlockingQueue<Int>()
        val release = CountDownLatch(1)
        val posted = Collections.synchronizedList(mutableListOf<String>())
        var calls = 0
        OtherAppPlaySender.post = { _, _, plays ->
            val call = synchronized(posted) { calls++ }
            entered.put(call)
            assertTrue(release.await(WAIT_S, TimeUnit.SECONDS))
            posted += plays.map { it.title }
        }
        val first = thread { runBlocking { OtherAppPlaySender.flush(context, pairing, OtherAppPlayQueue(file)) } }
        assertEquals(0, entered.poll(WAIT_S, TimeUnit.SECONDS))
        val second = thread { runBlocking { OtherAppPlaySender.flush(context, pairing, OtherAppPlayQueue(file)) } }
        assertNull("a second flush sends nothing while the first is sending", entered.poll(1, TimeUnit.SECONDS))
        OtherAppPlayQueue(file).add(play(2))
        release.countDown()
        first.join(WAIT_S * 1000)
        second.join(WAIT_S * 1000)
        assertEquals(listOf("Etude 0", "Etude 1", "Etude 2"), posted.toList())
        assertEquals(0, queue.size())
    }

    @Test
    fun aPlayGoesByItsMetadataWithLongTextShortened() {
        server.enqueue(stored(2))
        val long = "x".repeat(PlaysWire.TEXT_MAX + 40)
        val api = ApiClient(context, pairing.serverUrl, pairing.token)
        assertEquals(2, api.postPlays(listOf(play(0), play(1, album = null).copy(title = long))))
        val req = server.takeRequest()
        assertEquals("/api/device/plays", req.path)
        assertEquals("Bearer test-token", req.getHeader("Authorization"))
        val plays = JSONObject(req.body.readUtf8()).getJSONArray("plays")
        val first = plays.getJSONObject(0)
        assertEquals("Aurelio Benedetti", first.getString("artist"))
        assertEquals("Etude 0", first.getString("title"))
        assertEquals("Piano Diaries", first.getString("album"))
        assertEquals("Auxio", first.getString("source"))
        assertEquals(1_764_900_000L, first.getLong("played_at"))
        assertFalse(first.has("track_id"))
        val second = plays.getJSONObject(1)
        assertEquals(PlaysWire.TEXT_MAX, second.getString("title").length)
        assertFalse("no album key for an unknown album", second.has("album"))
    }

    @Test
    fun aFlushSendsEverythingInBatchesOfAtMostFiveHundred() = runBlocking {
        repeat(501) { queue.add(play(it)) }
        server.enqueue(stored(500))
        server.enqueue(stored(1))
        assertEquals(501, OtherAppPlaySender.flush(context, pairing, queue))
        assertEquals(500, JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("plays").length())
        assertEquals(1, JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("plays").length())
        assertEquals(0, queue.size())
    }

    @Test
    fun aFailedBatchStaysQueued() = runBlocking {
        repeat(3) { queue.add(play(it)) }
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error": "Busy"}"""))
        assertEquals(0, OtherAppPlaySender.flush(context, pairing, queue))
        assertEquals(3, queue.size())
        server.enqueue(stored(3))
        assertEquals(3, OtherAppPlaySender.flush(context, pairing, queue))
        assertEquals(0, queue.size())
    }

    @Test
    fun aReplyThatIsNotTheServersKeepsThePlays() = runBlocking {
        queue.add(play(0))
        // A captive portal answers 200 with its own page.
        server.enqueue(MockResponse().setResponseCode(200).setBody("<html><body>Sign in to the Wi-Fi</body></html>"))
        assertEquals(0, OtherAppPlaySender.flush(context, pairing, queue))
        assertEquals(1, queue.size())
        // Or JSON that isn't the server's reply.
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status": "ok"}"""))
        assertEquals(0, OtherAppPlaySender.flush(context, pairing, queue))
        assertEquals(1, queue.size())
    }

    @Test
    fun aRefusedBatchGoesOnePlayAtATimeAndOnlyTheRefusedPlayIsDropped() = runBlocking {
        repeat(3) { queue.add(play(it)) }
        val refused = MockResponse().setResponseCode(400).setBody("""{"error": "Bad play"}""")
        server.enqueue(refused) // the batch
        server.enqueue(stored(1)) // Etude 0
        server.enqueue(refused) // Etude 1
        server.enqueue(stored(1)) // Etude 2
        assertEquals(2, OtherAppPlaySender.flush(context, pairing, queue))
        assertEquals(0, queue.size())
        val sizes = (1..4).map { JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("plays").length() }
        assertEquals(listOf(3, 1, 1, 1), sizes)
    }

    @Test
    fun aFourHundredThatIsNotTheServersKeepsEveryPlay() = runBlocking {
        repeat(3) { queue.add(play(it)) }
        // A proxy or captive portal answering 400 with its own page.
        server.enqueue(MockResponse().setResponseCode(400).setBody("<html><body>Bad Request</body></html>"))
        assertEquals(0, OtherAppPlaySender.flush(context, pairing, queue))
        assertEquals(3, queue.size())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun nothingGoesToAServerBelowLevelEight() = runBlocking {
        Prefs.setAppApi(context, APP_API_PLAYS_BY_METADATA - 1)
        var calls = 0
        OtherAppPlaySender.post = { _, _, _ -> calls++ }
        queue.add(play(0))
        assertEquals(0, OtherAppPlaySender.flush(context, pairing, queue))
        assertEquals(0, calls)
        assertEquals(1, queue.size())
    }
}
