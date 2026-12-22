// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Music in the sync folder that Trobar didn't put there: counted for
 * Settings' note after every sync, offered for deletion only while
 * "Offer them for deletion" is on, and, once kept, never offered again.
 */
@RunWith(AndroidJUnit4::class)
class OtherFilesTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val ours = "Alice/Album/01 - Ours.mp3"
    private lateinit var server: MockWebServer
    private lateinit var tempDir: File
    private var treeBefore: String? = null

    @Before
    fun setUp() {
        tempDir = File(context.cacheDir, "other_${System.nanoTime()}").apply { mkdirs() }
        runBlocking {
            treeBefore = Prefs.treeUri(context).first()
            // A folder never used before: nothing found or kept in it yet.
            Prefs.setTreeUri(context, Uri.fromFile(tempDir).toString())
            Prefs.setOfferOtherFiles(context, false)
            Prefs.setPendingReplacedFiles(context, null)
        }
        server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val p = request.path ?: ""
                    val track = """{"track_id": 1, "relative_path": "$ours", "size": 10}"""
                    return when {
                        p.startsWith("/api/device/changes") -> MockResponse().setBody(
                            """{"to_download": [$track], "to_delete": [], "downloaded": [], "playlists": []}""")
                        p.startsWith("/api/device/file/1") -> MockResponse().setBody(Buffer().write(ByteArray(10)))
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
        runBlocking {
            Prefs.setOfferOtherFiles(context, false)
            Prefs.setPendingReplacedFiles(context, null)
            treeBefore.let { if (it != null) Prefs.setTreeUri(context, it) else Prefs.clearTreeUri(context) }
        }
        tempDir.deleteRecursively()
    }

    private fun put(path: String, bytes: Int) =
        File(tempDir, path).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(bytes)) }

    private fun sync(): SyncResult = runBlocking {
        val api = ApiClient(context, server.url("/").toString().trimEnd('/'), "t0k")
        SyncEngine.runIn(context, api, Uri.fromFile(tempDir)).also { SyncWorker.storeMissing(context, it) }
    }

    private fun offered(): List<ReplacedFileInfo> = runBlocking { parsePendingReplaced(Prefs.pendingOtherFiles(context).first()) }
    private fun summary(): Pair<Int, Long>? = runBlocking { Prefs.otherFilesSummary(context).first() }
    private fun offer(on: Boolean) = runBlocking { Prefs.setOfferOtherFiles(context, on) }

    @Test
    fun aSyncFindsTheFilesTrobarDidNotPutThere() {
        put("Bob/Low Tide.mp3", 300)
        put("Bob/cover.jpg", 50)
        val result = sync()
        assertTrue("Trobar's own track is written", File(tempDir, ours).isFile)
        assertEquals(listOf(ReplacedFileInfo("Bob/Low Tide.mp3", 300)), result.foreignFiles)
        assertEquals(300L, result.foreignBytes)
        assertEquals("the note counts them", 1 to 300L, summary())
    }

    @Test
    fun withTheOptionOffNothingIsOffered() {
        put("Bob/Low Tide.mp3", 300)
        sync()
        assertEquals(emptyList<ReplacedFileInfo>(), offered())
        assertTrue("and nothing is deleted", File(tempDir, "Bob/Low Tide.mp3").isFile)
    }

    @Test
    fun withTheOptionOnTheyAreOfferedAndTurningItOffTakesTheOfferAway() {
        put("Bob/Low Tide.mp3", 300)
        offer(true)
        sync()
        assertEquals(listOf(ReplacedFileInfo("Bob/Low Tide.mp3", 300)), offered())
        offer(false)
        assertEquals(emptyList<ReplacedFileInfo>(), offered())
        assertEquals("the note still says they're there", 1 to 300L, summary())
    }

    @Test
    fun keptFilesAreNeverOfferedAgainButNewOnesAre() {
        put("Bob/Low Tide.mp3", 300)
        offer(true)
        sync()
        runBlocking { Prefs.keepOtherFiles(context, offered().map { it.relativePath }) }
        assertEquals(emptyList<ReplacedFileInfo>(), offered())
        put("Bob/Ferry Lights.mp3", 200)
        sync()
        assertEquals(listOf(ReplacedFileInfo("Bob/Ferry Lights.mp3", 200)), offered())
        assertEquals("the note counts kept ones too", 2 to 500L, summary())
    }

    @Test
    fun aKeptPathMatchesWithoutCase() {
        // On the card's storage these are one file.
        put("Bob/Low Tide.mp3", 300)
        offer(true)
        runBlocking { Prefs.keepOtherFiles(context, listOf("bob/low tide.MP3")) }
        sync()
        assertEquals(emptyList<ReplacedFileInfo>(), offered())
    }

    @Test
    fun oldCopiesAreOfferedOnTheirOwnNotHereAndOnceKeptNeverHere() {
        put("Alice/Album/01 - Ours.opus", 70)
        val old = listOf(ReplacedFileInfo("Alice/Album/01 - Ours.opus", 70))
        runBlocking { Prefs.setPendingReplacedFiles(context, replacedJson(old)) }
        offer(true)
        sync()
        assertEquals("listed once, as an old copy", emptyList<ReplacedFileInfo>(), offered())
        runBlocking { keepReplacedFiles(context, old) }
        sync()
        assertEquals("kept as an old copy is kept here too", emptyList<ReplacedFileInfo>(), offered())
    }

    @Test
    fun deletingRemovesThemAndTheNoteCountsWhatIsLeft() {
        val a = put("Bob/Low Tide.mp3", 300)
        put("Bob/Ferry Lights.mp3", 200)
        offer(true)
        sync()
        runBlocking { deleteOtherFiles(context, offered().filter { it.relativePath == "Bob/Low Tide.mp3" }) }
        assertFalse("the chosen file is deleted", a.exists())
        assertTrue("the other stays", File(tempDir, "Bob/Ferry Lights.mp3").isFile)
        assertTrue("Trobar's own stays", File(tempDir, ours).isFile)
        assertEquals(1 to 200L, summary())
    }

    @Test
    fun oneThatCannotBeDeletedStaysOffered() {
        // The test runs as the app's own user, not as root: a folder it
        // can't write keeps the file in it.
        val held = put("Locked/Low Tide.mp3", 300)
        val freed = put("Bob/Ferry Lights.mp3", 200)
        val locked = File(tempDir, "Locked")
        assertTrue(locked.setWritable(false, false))
        try {
            val listed = listOf(ReplacedFileInfo("Locked/Low Tide.mp3", 300), ReplacedFileInfo("Bob/Ferry Lights.mp3", 200))
            runBlocking {
                Prefs.setPendingOtherFiles(context, replacedJson(listed))
                deleteOtherFiles(context, listed)
            }
            assertEquals(listOf(ReplacedFileInfo("Locked/Low Tide.mp3", 300)), offered())
            assertTrue("the one that couldn't be deleted is still there", held.isFile)
            assertFalse("the other is deleted", freed.exists())
        } finally {
            locked.setWritable(true, false)
        }
    }

    @Test
    fun anotherFolderStartsAfresh() {
        put("Bob/Low Tide.mp3", 300)
        offer(true)
        sync()
        runBlocking { Prefs.keepOtherFiles(context, listOf("Bob/Other.mp3")) }
        runBlocking { Prefs.setTreeUri(context, Uri.fromFile(tempDir).toString()) }
        assertEquals("the same folder again keeps what it had", 1 to 300L, summary())
        val other = File(context.cacheDir, "other2_${System.nanoTime()}").apply { mkdirs() }
        try {
            runBlocking { Prefs.setTreeUri(context, Uri.fromFile(other).toString()) }
            assertNull(summary())
            assertEquals(emptyList<ReplacedFileInfo>(), offered())
        } finally {
            other.deleteRecursively()
        }
    }

    @Test
    fun settingsSaysTheFolderIsNotOnlyTrobarsAndTheSwitchStartsOff() {
        runBlocking { Prefs.recordOtherFiles(context, listOf(ReplacedFileInfo("Bob/Low Tide.mp3", 300), ReplacedFileInfo("Bob/B.mp3", 200))) }
        compose.setContent { MaterialTheme { Column { OtherFilesSettings() } } }
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithTag("other_files_note").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("other_files_note")
            .assertTextContains("This folder isn't only Trobar's: it also holds 2 music files (", substring = true)
        compose.onNodeWithTag("other_files_switch").assertIsOff().performClick()
        compose.waitUntil(UI_WAIT_MS) { runBlocking { Prefs.offerOtherFiles(context).first() } }
        compose.onNodeWithTag("other_files_switch").assertIsOn()
    }

    @Test
    fun beforeAnySyncHasMeasuredTheFolderSettingsSaysNothing() {
        compose.setContent { MaterialTheme { Column { OtherFilesSettings() } } }
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithTag("other_files_note").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithTag("other_files_switch").fetchSemanticsNodes().size)
    }
}
