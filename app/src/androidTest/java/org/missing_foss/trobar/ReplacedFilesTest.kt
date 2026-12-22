// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * A track sent again under a new name after a format change names the file
 * it replaces. Once the new file is written, the old one is listed for the
 * person to delete or keep: never deleted by the sync, and listed before the
 * ack, since the server stops naming it after that.
 */
@RunWith(AndroidJUnit4::class)
class ReplacedFilesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val content = ByteArray(10) { it.toByte() }
    private val oldPath = "A/B/01 - T.opus"
    private val newPath = "A/B/01 - T.mp3"
    private lateinit var server: MockWebServer
    private lateinit var tempDir: File
    @Volatile private var replaces: String? = oldPath
    // Where the server sends the track now.
    @Volatile private var sentAs: String = newPath
    @Volatile private var pending = true
    // What the stored list held when the ack arrived.
    @Volatile private var listedAtAck: String? = "not acked"

    @Before
    fun setUp() {
        runBlocking { Prefs.setPendingReplacedFiles(context, null) }
        tempDir = File(context.cacheDir, "replaced_${System.nanoTime()}").apply { mkdirs() }
        server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val p = request.path ?: ""
                    val r = replaces?.let { """, "replaces": "$it"""" } ?: ""
                    val track = """{"track_id": 1, "relative_path": "$sentAs", "size": 10$r}"""
                    return when {
                        p.startsWith("/api/device/changes") -> MockResponse().setBody(
                            if (pending) """{"to_download": [$track], "to_delete": [], "downloaded": [], "playlists": []}"""
                            else """{"to_download": [], "to_delete": [], "downloaded": [$track], "playlists": []}""")
                        p.startsWith("/api/device/file/1") -> MockResponse().setBody(Buffer().write(content))
                        p.startsWith("/api/device/ack") -> {
                            listedAtAck = runBlocking { Prefs.pendingReplacedFiles(context).first() }
                            pending = false
                            MockResponse().setBody("{}")
                        }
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
        runBlocking { Prefs.setPendingReplacedFiles(context, null) }
    }

    private fun oldCopy(path: String = oldPath, bytes: Int = 7) =
        File(tempDir, path).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(bytes)) }

    private fun sync(): SyncResult = runBlocking {
        val api = ApiClient(context, server.url("/").toString().trimEnd('/'), "t0k")
        SyncEngine.runIn(context, api, Uri.fromFile(tempDir))
    }

    private fun listed(): List<ReplacedFileInfo> = runBlocking { parsePendingReplaced(Prefs.pendingReplacedFiles(context).first()) }

    @Test
    fun theOldCopyIsListedBeforeTheAckAndKept() {
        val old = oldCopy()
        assertEquals(1, sync().downloaded)
        assertTrue("the new file is written", File(tempDir, newPath).isFile)
        assertTrue("the old copy is never deleted by the sync", old.isFile)
        assertEquals(listOf(ReplacedFileInfo(oldPath, 7)), listed())
        assertEquals("listed before the ack", listOf(ReplacedFileInfo(oldPath, 7)), parsePendingReplaced(listedAtAck))
    }

    @Test
    fun aSecondSyncListsItOnce() {
        oldCopy()
        sync()
        pending = true
        sync()
        assertEquals(listOf(ReplacedFileInfo(oldPath, 7)), listed())
    }

    @Test
    fun anOldCopyAlreadyGoneIsNotListed() {
        sync()
        assertEquals(emptyList<ReplacedFileInfo>(), listed())
    }

    @Test
    fun aNameDifferingOnlyByCaseIsTheNewFileItself() {
        replaces = newPath.lowercase()
        oldCopy(newPath.lowercase())
        sync()
        assertEquals(emptyList<ReplacedFileInfo>(), listed())
    }

    @Test
    fun withoutReplacesNothingIsListed() {
        replaces = null
        oldCopy()
        sync()
        assertEquals(emptyList<ReplacedFileInfo>(), listed())
    }

    @Test
    fun deletingRemovesTheOldCopyAndClearsTheList() {
        val old = oldCopy()
        sync()
        runBlocking {
            val before = Prefs.treeUri(context).first()
            Prefs.setTreeUri(context, Uri.fromFile(tempDir).toString())
            try {
                deleteReplacedFiles(context, listed())
            } finally {
                if (before != null) Prefs.setTreeUri(context, before) else Prefs.clearTreeUri(context)
            }
        }
        assertFalse("the old copy is deleted", old.exists())
        assertTrue("the new one stays", File(tempDir, newPath).isFile)
        assertEquals(emptyList<ReplacedFileInfo>(), listed())
    }

    @Test
    fun switchingBackTakesTheOldCopyOffTheList() {
        // Opus, then MP3: the .opus is listed. Then back: the track lands at
        // the .opus path again, which is Trobar's file once more.
        oldCopy()
        sync()
        assertEquals(listOf(ReplacedFileInfo(oldPath, 7)), listed())
        sentAs = oldPath
        replaces = newPath
        pending = true
        sync()
        assertEquals(listOf(ReplacedFileInfo(newPath, 10)), listed())
        runBlocking {
            val before = Prefs.treeUri(context).first()
            Prefs.setTreeUri(context, Uri.fromFile(tempDir).toString())
            try {
                deleteReplacedFiles(context, listed())
            } finally {
                if (before != null) Prefs.setTreeUri(context, before) else Prefs.clearTreeUri(context)
            }
        }
        assertTrue("the copy Trobar manages stays", File(tempDir, oldPath).isFile)
        assertFalse("the one it replaced goes", File(tempDir, newPath).exists())
    }

    @Test
    fun aDownloadLandingOnAListedPathTakesItOffEvenWithoutReplaces() {
        runBlocking { Prefs.setPendingReplacedFiles(context, replacedJson(listOf(ReplacedFileInfo(newPath, 7)))) }
        replaces = null
        sync()
        assertEquals(emptyList<ReplacedFileInfo>(), listed())
    }

    @Test
    fun aListedPathDifferingOnlyByCaseFromTheLandedOneIsTakenOff() {
        // On FAT these are one file: the one this download just wrote.
        val listedAs = newPath.lowercase()
        runBlocking { Prefs.setPendingReplacedFiles(context, replacedJson(listOf(ReplacedFileInfo(listedAs, 7)))) }
        assertTrue(listedAs != newPath)
        replaces = null
        sync()
        assertEquals(emptyList<ReplacedFileInfo>(), listed())
    }
}
