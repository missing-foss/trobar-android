// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** What the phone keeps of the server's answers, and who is ever given one. */
@RunWith(AndroidJUnit4::class)
class OfflineAnswersTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var server: MockWebServer
    private val url get() = server.url("/").toString()

    @Before
    fun start() {
        OfflineAnswers.clear(context)
        server = MockWebServer()
        server.start()
    }

    @After
    fun stop() {
        server.shutdown()
        OfflineAnswers.clear(context)
    }

    private fun http(token: String = TOKEN) = AppApiHttp(context, url, token)

    private fun answer(body: String) = server.enqueue(MockResponse().setBody(body))
    private fun noServer() = server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
    private fun serverError() = server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error": "down"}"""))

    private fun read(http: AppApiHttp, reads: OfflineReads?, live: Boolean = false): String = runBlocking {
        withContext(Dispatchers.IO + (reads?.context() ?: kotlin.coroutines.EmptyCoroutineContext)) {
            http.get(http.url("thing"), "thing", live)
        }
    }

    private fun assertFails(block: () -> Unit) {
        try {
            block()
            fail("expected the read to fail")
        } catch (expected: IOException) {
            // as it always did
        }
    }

    private fun deviceInfo(reads: OfflineReads?): DeviceInfo = runBlocking {
        withContext(Dispatchers.IO + (reads?.context() ?: kotlin.coroutines.EmptyCoroutineContext)) {
            ApiClient(context, url, TOKEN).getDeviceInfo()
        }
    }

    private val info = """{"name": "Pixel", "max_size_bytes": 1000, "device_type": "phone"}"""

    @Test
    fun settingsDeviceInfoIsAnsweredFromTheCopyOnlyInsideItsLoad() {
        answer(info)
        assertEquals("Pixel", deviceInfo(null).name)
        noServer()
        assertFails { deviceInfo(null) } // the sync worker and the probe: no copy
        noServer()
        val reads = OfflineReads()
        val copy = deviceInfo(reads)
        assertEquals("Pixel", copy.name)
        assertEquals(1000L, copy.maxSizeBytes)
        if (reads.oldestCopy == null) fail("the copy was served without its age")
    }

    @Test
    fun aRefusedTokenOnDeviceInfoIsNeverAnsweredFromTheCopy() {
        answer(info)
        deviceInfo(null)
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error": "unknown token"}"""))
        val reads = OfflineReads()
        assertFails { deviceInfo(reads) }
        assertNull(reads.oldestCopy)
        serverError()
        assertFails { deviceInfo(OfflineReads()) }
    }

    @Test
    fun deviceInfoIsGoneAfterUnpairing() {
        answer(info)
        deviceInfo(null)
        OfflineAnswers.clear(context)
        noServer()
        assertFails { deviceInfo(OfflineReads()) }
    }

    @Test
    fun aScreensLoadIsAnsweredFromTheCopyAndToldItsAge() {
        answer("""{"n": 1}""")
        read(http(), null)
        noServer()
        val reads = OfflineReads()
        assertEquals("""{"n": 1}""", read(http(), reads))
        val age = reads.oldestCopy
        if (age == null || age > System.currentTimeMillis()) fail("no age, or one from the future: $age")
    }

    @Test
    fun aReadFromTheServerTellsNoAge() {
        answer("""{"n": 1}""")
        val reads = OfflineReads()
        read(http(), reads)
        assertNull(reads.oldestCopy)
    }

    @Test
    fun outsideAScreensLoadTheReadFailsAsItAlwaysDid() {
        // The sync, the probe and the background notices decide on what they
        // read: they never get an old answer.
        answer("""{"n": 1}""")
        read(http(), null)
        noServer()
        assertFails { read(http(), null) }
    }

    @Test
    fun aServerThatAnsweredWithAnErrorIsNeverAnsweredFromTheCopy() {
        answer("""{"n": 1}""")
        read(http(), null)
        serverError()
        assertFails { read(http(), OfflineReads()) }
    }

    @Test
    fun aLiveStateIsNeitherKeptNorServed() {
        answer("""{"running": true}""")
        read(http(), null, live = true)
        noServer()
        assertFails { read(http(), OfflineReads(), live = true) }
        assertNull(http().kept(http().url("thing")))
    }

    @Test
    fun aLiveReadIsNeverAnsweredFromACopyEvenWhenOneIsThere() {
        val http = http()
        http.keep(http.url("thing"), """{"running": true}""", 1_000L)
        noServer()
        assertFails { read(http, OfflineReads(), live = true) }
    }

    @Test
    fun anAnswerReadInOneLanguageIsNotServedInAnother() {
        // The app follows the device here, so the device's language is the app's.
        assertEquals(AppLanguage.SYSTEM, AppLanguage.choice(context))
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            answer("""{"n": 1}""")
            read(http(), null)
            Locale.setDefault(Locale.FRENCH)
            noServer()
            assertFails { read(http(), OfflineReads()) }
            Locale.setDefault(Locale.ENGLISH)
            noServer()
            assertEquals("""{"n": 1}""", read(http(), OfflineReads()))
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun pastTheCapTheAnswerReadLongestAgoGoes() {
        val dir = File(context.filesDir, "offline_answers").apply { mkdirs() }
        val oldest = File(dir, "oldest").apply { writeText("{}") }
        assertTrue(oldest.setLastModified(1_000L))
        repeat(OfflineAnswers.MAX_ANSWERS - 1) { i -> File(dir, "a$i").apply { writeText("{}") }.setLastModified(2_000_000L + i) }
        val http = http()
        http.keep(http.url("new"), "1", System.currentTimeMillis())
        assertFalse(oldest.exists())
        assertEquals(OfflineAnswers.MAX_ANSWERS, dir.listFiles()!!.size)
        assertEquals("1", http.kept(http.url("new"))?.body)
    }

    @Test
    fun clearingAlsoDeletesTheLibrarysOldCopy() {
        val old = File(context.filesDir, "library_artists.json").apply { writeText("[]") }
        OfflineAnswers.clear(context)
        assertFalse(old.exists())
    }

    @Test
    fun anotherPairingIsNeverGivenThisOnesAnswers() {
        answer("""{"n": 1}""")
        read(http(), null)
        noServer()
        assertFails { read(http(token = "another-device"), OfflineReads()) }
    }

    @Test
    fun theAgeIsTheOldestAnswerTheLoadWasGiven() {
        val http = http()
        http.keep(http.url("old"), "1", 1_000L)
        http.keep(http.url("new"), "2", 5_000L)
        noServer()
        noServer()
        val reads = OfflineReads()
        runBlocking {
            withContext(Dispatchers.IO + reads.context()) {
                coroutineScope {
                    val a = async { http.get(http.url("new"), "new") }
                    val b = async { http.get(http.url("old"), "old") }
                    a.await() + b.await()
                }
            }
        }
        assertEquals(1_000L, reads.oldestCopy)
    }

    @Test
    fun unpairingDeletesEveryAnswer() {
        answer("""{"n": 1}""")
        read(http(), null)
        runBlocking { SyncWorker.unpair(context) }
        assertNull(http().kept(http().url("thing")))
    }

    private companion object {
        const val TOKEN = "test-token"
    }
}
