// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
// The basket screen against an in-memory App API: sections grouped by
// device, the two removals, a send's result surfaced, and the sync that
// starts after a send only when this phone was the target, with the send's
// result still said; a header that holds a long device name at the largest
// font scale, and rows that each carry the same square of art.

package org.missing_foss.trobar

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch

@RunWith(AndroidJUnit4::class)
class BasketScreenTest {
    @get:Rule
    val compose = composeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var server: MockWebServer
    private lateinit var api: FakeAppApi
    private var syncNowCalls = 0
    private var showSyncCalls = 0
    private val sentAll = mutableListOf<Pair<String, Boolean>>()
    private lateinit var shared: AppState
    private var syncBlock: Int? = null

    @Before
    fun startServer() {
        runBlocking {
            // The emulator's network counts as any of the modes; the offer
            // must not depend on which transport it happens to report.
            Prefs.setNetworkMode(context, Prefs.NETWORK_ANY)
        }
        syncNowCalls = 0
        showSyncCalls = 0
        sentAll.clear()
        syncBlock = null
        OfflineAnswers.clear(context)
        api = FakeAppApi()
        server = MockWebServer()
        server.dispatcher = api
        server.start()
    }

    @After
    fun stopServer() {
        server.shutdown()
    }

    // A round trip plus a store read inside one wait; generous on purpose,
    // a pass returns the moment the text is there.
    private fun waitForText(text: String) {
        compose.waitUntil(timeoutMillis = 30_000) {
            compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForSend(device: String): SemanticsNodeInteraction {
        compose.waitUntil(timeoutMillis = 30_000) {
            compose.onAllNodesWithContentDescription("Send $device").fetchSemanticsNodes().isNotEmpty()
        }
        return compose.onNodeWithContentDescription("Send $device")
    }

    private fun setScreen(fontScale: Float? = null) {
        val pairing = Prefs.Pairing(serverUrl = server.url("/").toString(), token = "test-token")
        shared = testAppState(context, pairing)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale ?: density.fontScale),
                LocalManualSync provides ManualSync(start = {}, blockedBy = { syncBlock }),
            ) {
                MaterialTheme {
                    BasketScreen(pairing = pairing, onBack = {}, onSyncNow = { syncNowCalls++ }, onShowSync = { showSyncCalls++ },
                        shared = shared, onSentAll = { message, offer -> sentAll += message to offer })
                }
            }
        }
    }

    private fun layoutOf(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        return layouts.single()
    }

    // The empty basket: the target device's state, and Sync now for this phone.

    @Test
    fun offlineTheBasketShowsWhatWasLastReadAndSaysHowOld() {
        api.items += FakeAppApi.Item(10, "album", "Aphelion||Parallax", "Parallax", mutableListOf(1L))
        // An earlier visit, while the server answered.
        val pairing = Prefs.Pairing(serverUrl = server.url("/").toString(), token = "test-token")
        assertNull(runBlocking { testAppState(context, pairing).reload() })
        api.dropEverything = true
        setScreen()
        compose.waitUntil(timeoutMillis = UI_WAIT_MS) {
            compose.onAllNodesWithTag("basket_offline").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Parallax").assertExists()
        api.dropEverything = false
        compose.onNodeWithText("Retry").performClick()
        compose.waitUntil(timeoutMillis = UI_WAIT_MS) {
            compose.onAllNodesWithTag("basket_offline").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText("Parallax").assertExists()
    }

    /** A copy on screen, then the server back: the basket was kept while it answered. */
    private fun openOfflineThenServerBack() {
        val pairing = Prefs.Pairing(serverUrl = server.url("/").toString(), token = "test-token")
        assertNull(runBlocking { testAppState(context, pairing).reload() })
        api.dropEverything = true
        setScreen()
        compose.waitUntil(timeoutMillis = UI_WAIT_MS) {
            compose.onAllNodesWithTag("basket_offline").fetchSemanticsNodes().isNotEmpty()
        }
        api.dropEverything = false
    }

    private fun waitForTheLineToGo() = compose.waitUntil(timeoutMillis = UI_WAIT_MS) {
        compose.onAllNodesWithTag("basket_offline").fetchSemanticsNodes().isEmpty()
    }

    @Test
    fun offlineARemoveThatGoesThroughShowsTheServersBasketAndEndsTheLine() {
        api.stage(10, "Alpha||X", 1, 2)
        api.stage(11, "Alpha||Y", 1)
        openOfflineThenServerBack()
        compose.onAllNodesWithContentDescription("Actions for X")[0].performClick()
        compose.onNodeWithText("Remove from basket").performClick()
        compose.waitUntil(timeoutMillis = UI_WAIT_MS) { compose.onAllNodesWithText("X").fetchSemanticsNodes().isEmpty() }
        assertEquals(1, api.items.size)
        waitForTheLineToGo()
        compose.onNodeWithText("Y").assertExists()
    }

    @Test
    fun offlineASendThatGoesThroughShowsTheServersBasketAndEndsTheLine() {
        api.stage(10, "Alpha||X", 2)
        api.stage(11, "Alpha||Y", 1)
        openOfflineThenServerBack()
        waitForSend("Car").performClick()
        waitForText("Sent")
        assertEquals(listOf(listOf(2L)), api.sends)
        waitForTheLineToGo()
    }

    @Test
    fun anEmptyBasketForThisPhoneSaysUpToDateAndSyncsNow() {
        setScreen()
        compose.waitForText("Up to date")
        compose.onNodeWithText("This phone has everything that is selected for it.").assertExists()
        compose.onNodeWithTag("basket_target").assertTextContains("Pixel · this phone", substring = true)
        compose.onNodeWithText("Sync now").performClick()
        assertEquals(1, syncNowCalls)
    }

    @Test
    fun anEmptyBasketSaysWhatTheServerStillHasToSendThisPhone() {
        api.pendingCounts[1L] = 12
        setScreen()
        compose.waitForText("12 tracks to download")
        compose.onNodeWithText("Sent to this phone, not downloaded yet.").assertExists()
        compose.onNodeWithText("Sync now").assertIsEnabled()
    }

    /** Tracks deleted from the phone wait for the question, not shown here:
     * the basket says what the server has to send, here nothing. */
    @Test
    fun tracksDeletedFromThePhoneAreNotShownInTheBasket() {
        val missing = """[{"track_id":7,"relative_path":"Aphelion/Parallax/01 One.flac"}]"""
        runBlocking { Prefs.setPendingMissingTracks(context, missing) }
        try {
            setScreen()
            compose.waitForText("Up to date")
            compose.onAllNodesWithText("Show which").assertCountEquals(0)
            compose.onNodeWithText("Sync now").assertIsEnabled()
        } finally {
            runBlocking { Prefs.setPendingMissingTracks(context, null) }
        }
    }

    private fun withGone(json: String, body: () -> Unit) {
        runBlocking { Prefs.setPendingGoneTracks(context, json) }
        try { body() } finally { runBlocking { Prefs.setPendingGoneTracks(context, null) } }
    }

    private val goneWithCopies = """[{"track_id":7,"relative_path":"Aphelion/Parallax/01 Apoapsis.flac","copy":true},""" +
        """{"track_id":9,"relative_path":"Aphelion/Parallax/02 Perihelion.flac","copy":true}]"""

    @Test
    fun tracksNoLongerOnTheServerAreKeptForGood() = withGone(goneWithCopies) {
        setScreen()
        compose.waitForText("2 tracks are no longer on the server")
        compose.onNodeWithText("Their files left the server's library. Your copies stay on this phone, and still play, until you choose.")
            .assertExists()
        compose.onAllNodesWithText("Sync now").assertCountEquals(0) // the choice comes first
        compose.onNodeWithText("Show which").performClick()
        compose.onNodeWithTag("missing_tracks_list")
            .assertTextEquals("Aphelion/Parallax/01 Apoapsis.flac\nAphelion/Parallax/02 Perihelion.flac")
        compose.onNodeWithTag("gone_keep").performClick()
        compose.waitUntil(timeoutMillis = UI_WAIT_MS) { api.goneKeeps.isNotEmpty() }
        assertEquals(listOf("""{"keep":[7,9]}"""), api.goneKeeps.toList())
        assertEquals(emptyList<String>(), api.missingResolutions.toList()) // nothing without a copy to forget
        compose.waitForText("Kept on this phone: 2 tracks. Trobar no longer syncs them and will never delete them.")
        compose.onAllNodesWithText("2 tracks are no longer on the server").assertCountEquals(0)
        compose.onNodeWithText("Sync now").assertExists()
    }

    @Test
    fun theKeptNoticeEndsWhenTheNextSyncStarts() = withGone(goneWithCopies) {
        // A kept track can come back to the library and be synced again:
        // after that, "kept, never deleted" would no longer be true of it.
        val pairing = Prefs.Pairing(serverUrl = server.url("/").toString(), token = "test-token")
        shared = testAppState(context, pairing)
        runBlocking { shared.reload() }
        var status by mutableStateOf(SyncStatus(SyncPhase.IDLE))
        compose.setContent { MaterialTheme { EmptyBasket(pairing, shared, onSyncNow = { syncNowCalls++ }, status = status) } }
        compose.waitForText("2 tracks are no longer on the server")
        compose.onNodeWithTag("gone_keep").performClick()
        compose.waitForText("Kept on this phone: 2 tracks. Trobar no longer syncs them and will never delete them.")
        status = SyncStatus(SyncPhase.RUNNING, done = 0, total = 13)
        compose.waitForText("Sync in progress… 0 / 13")
        compose.onAllNodesWithTag("gone_kept").assertCountEquals(0)
        status = SyncStatus(SyncPhase.SUCCEEDED, result = WorkSyncResult(13, 0, 0, null))
        compose.waitForIdle()
        compose.onAllNodesWithTag("gone_kept").assertCountEquals(0)
    }

    /** A sync folder in the app's cache with these files in it, set as the
     * folder for [body], then gone. */
    private fun withFolder(paths: List<String>, readable: Boolean = true, body: (java.io.File) -> Unit) {
        val dir = java.io.File(context.cacheDir, "gone_${System.nanoTime()}")
        if (readable) paths.forEach { java.io.File(dir, it).apply { parentFile!!.mkdirs(); writeText("x") } }
        runBlocking { Prefs.setTreeUri(context, android.net.Uri.fromFile(dir).toString()) }
        try { body(dir) } finally {
            runBlocking { Prefs.clearTreeUri(context) }
            dir.deleteRecursively()
        }
    }

    @Test
    fun deleteAsksFirstThenDeletesTheFilesAndTellsTheServer() = withGone(goneWithCopies) {
        withFolder(listOf("Aphelion/Parallax/01 Apoapsis.flac", "Aphelion/Parallax/02 Perihelion.flac")) { dir ->
            setScreen()
            compose.waitForText("2 tracks are no longer on the server")
            compose.onNodeWithTag("gone_delete").performClick()
            compose.waitForText("Delete 2 tracks from this phone?")
            compose.onNodeWithText("They're no longer on the server, so Trobar can't download them again.").assertExists()
            compose.onNodeWithText("Cancel").performClick()
            compose.onAllNodesWithText("Delete 2 tracks from this phone?").assertCountEquals(0)
            assertEquals(emptyList<String>(), api.acks.toList())
            assertTrue("nothing deleted on Cancel", java.io.File(dir, "Aphelion/Parallax/01 Apoapsis.flac").isFile)
            compose.onNodeWithTag("gone_delete").performClick()
            compose.onNodeWithTag("gone_delete_confirm").performClick()
            compose.waitUntil(timeoutMillis = UI_WAIT_MS) { api.acks.size == 2 }
            assertEquals(listOf("""{"track_id":7,"status":"removed"}""", """{"track_id":9,"status":"removed"}"""),
                api.acks.toList())
            assertFalse(java.io.File(dir, "Aphelion/Parallax/01 Apoapsis.flac").exists())
            assertFalse(java.io.File(dir, "Aphelion/Parallax/02 Perihelion.flac").exists())
            assertEquals(emptyList<String>(), api.goneKeeps.toList())
            compose.waitForText("Up to date")
        }
    }

    /** A folder that can't be read (its permission taken back): Delete
     * deletes nothing, tells the server nothing, and the notice stays. */
    @Test
    fun deleteOnAFolderThatCantBeReadTellsTheServerNothing() = withGone(goneWithCopies) {
        withFolder(emptyList(), readable = false) {
            setScreen()
            compose.waitForText("2 tracks are no longer on the server")
            compose.onNodeWithTag("gone_delete").performClick()
            compose.onNodeWithTag("gone_delete_confirm").performClick()
            compose.waitUntil(timeoutMillis = UI_WAIT_MS) { compose.onAllNodesWithTag("gone_delete").fetchSemanticsNodes().isNotEmpty() }
            Thread.sleep(1_000) // give a wrong ack the time to be sent
            assertEquals(emptyList<String>(), api.acks.toList())
            compose.onNodeWithText("2 tracks are no longer on the server").assertExists()
        }
    }

    @Test
    fun tracksWithNoCopyHereAreForgotten() = withGone(
        """[{"track_id":5,"relative_path":"Kestrel/Act/01 One.flac","copy":false}]""",
    ) {
        setScreen()
        compose.waitForText("1 track is no longer on the server")
        compose.onNodeWithText("Trobar tried to download them, but their files left the server. This phone has no copy of them.")
            .assertExists()
        compose.onAllNodesWithTag("gone_keep").assertCountEquals(0)
        compose.onNodeWithTag("gone_forget").assertTextEquals("Forget them").performClick()
        compose.waitUntil(timeoutMillis = UI_WAIT_MS) { api.missingResolutions.isNotEmpty() }
        assertEquals(listOf("""{"redownload":[],"exclude":[5]}"""), api.missingResolutions.toList())
        compose.waitForText("Up to date")
    }

    @Test
    fun keepingAMixedListKeepsTheCopiesAndForgetsTheRest() = withGone(
        """[{"track_id":7,"relative_path":"A/1.flac","copy":true},{"track_id":5,"relative_path":"A/2.flac","copy":false}]""",
    ) {
        setScreen()
        compose.waitForText("2 tracks are no longer on the server")
        compose.onNodeWithTag("gone_keep").performClick()
        compose.waitUntil(timeoutMillis = UI_WAIT_MS) { api.goneKeeps.isNotEmpty() && api.missingResolutions.isNotEmpty() }
        assertEquals(listOf("""{"keep":[7]}"""), api.goneKeeps.toList())
        assertEquals(listOf("""{"redownload":[],"exclude":[5]}"""), api.missingResolutions.toList())
        compose.waitForText("Kept on this phone: 1 track. Trobar no longer syncs it and will never delete it.")
    }

    @Test
    fun aRunShowsInTheBasketHoldsSyncNowAndItsEndReadsTheCountAgain() {
        api.pendingCounts[1L] = 12
        val pairing = Prefs.Pairing(serverUrl = server.url("/").toString(), token = "test-token")
        shared = testAppState(context, pairing)
        runBlocking { shared.reload() }
        var status by mutableStateOf(SyncStatus(SyncPhase.IDLE))
        compose.setContent { MaterialTheme { EmptyBasket(pairing, shared, onSyncNow = { syncNowCalls++ }, status = status) } }
        compose.waitForText("12 tracks to download")
        // First the check for files deleted from the phone, then its progress
        // under Sync now, which waits for it to end.
        status = SyncStatus(SyncPhase.RUNNING, checking = true)
        compose.waitForText("Checking the files on this phone…")
        compose.onNodeWithText("Sync now").assertIsNotEnabled()
        status = SyncStatus(SyncPhase.RUNNING, done = 7, total = 12)
        compose.waitForText("Sync in progress… 7 / 12")
        compose.onNodeWithText("Sync now").assertIsNotEnabled()
        // At its end the basket reads the devices again: nothing left to send.
        api.pendingCounts[1L] = 0
        status = SyncStatus(SyncPhase.SUCCEEDED, result = WorkSyncResult(12, 0, 0, null))
        compose.waitForText("Up to date")
        compose.onNodeWithText("Sync now").assertIsEnabled()
    }

    @Test
    fun aWaitingSyncLeavesSyncNowOpenToStartItAgain() {
        api.pendingCounts[1L] = 12
        val pairing = Prefs.Pairing(serverUrl = server.url("/").toString(), token = "test-token")
        shared = testAppState(context, pairing)
        runBlocking { shared.reload() }
        val status = SyncStatus(SyncPhase.WAITING, waitingReason = R.string.sync_blocked_needs_unmetered)
        compose.setContent { MaterialTheme { EmptyBasket(pairing, shared, onSyncNow = { syncNowCalls++ }, status = status) } }
        compose.waitUntil(timeoutMillis = UI_WAIT_MS) { compose.onAllNodesWithText("Sync now").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Sync now").assertIsEnabled().performClick()
        compose.waitUntil(timeoutMillis = UI_WAIT_MS) { syncNowCalls == 1 }
    }

    @Test
    fun theTargetLineChangesTheDeviceAndAnotherDeviceHasNoSyncNow() {
        api.pendingCounts[2L] = 5
        api.lastSeen[2L] = "2026-11-14 09:30:00"
        try {
            setScreen()
            compose.waitForText("Up to date")
            compose.onNodeWithTag("basket_target").performClick()
            compose.onNodeWithText("Car").performClick()
            compose.waitForText("5 tracks waiting")
            compose.onNodeWithText("They download the next time Car syncs. Sync now is for this phone only.").assertExists()
            compose.onNodeWithText("Last seen", substring = true).assertExists()
            compose.onAllNodesWithText("Sync now").assertCountEquals(0)
            compose.onNodeWithTag("basket_target").assertTextContains("Car", substring = true)
        } finally {
            runBlocking { Prefs.clearHeaderDevice(context) }
        }
    }

    // A section's device changes it: its items follow to the device chosen.

    @Test
    fun aSectionsDeviceMovesItsItemsToTheOneChosen() {
        api.stage(10, "Alpha||X", 1L)
        api.stage(11, "Beta||Y", 1L)
        setScreen()
        compose.waitUntil(timeoutMillis = UI_WAIT_MS) { compose.onAllNodesWithTag("basket_section_device").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("basket_section_device").performClick()
        compose.onNodeWithText("Car").performClick()
        compose.waitUntil(timeoutMillis = UI_WAIT_MS) { api.items.size == 2 && api.items.all { it.deviceIds == listOf(2L) } }
        compose.waitUntil(timeoutMillis = UI_WAIT_MS) { compose.onAllNodesWithContentDescription("Send Car").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithContentDescription("Send Pixel").assertCountEquals(0)
    }

    @Test
    fun aMoveThatFailsLeavesTheItemsWhereTheyWere() {
        api.stage(10, "Alpha||X", 1L)
        api.stage(11, "Beta||Y", 1L)
        api.failStagingAfter = api.staged.size // every stage from here on fails
        setScreen()
        compose.waitUntil(timeoutMillis = UI_WAIT_MS) { compose.onAllNodesWithTag("basket_section_device").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("basket_section_device").performClick()
        compose.onNodeWithText("Car").performClick()
        compose.waitForText("Storage failed", substring = true)
        assertEquals(listOf(listOf(1L), listOf(1L)), api.items.map { it.deviceIds.toList() })
    }

    @Test
    fun aMoveThatFailsPartWayLosesNothing() {
        api.stage(10, "Alpha||X", 1L)
        api.stage(11, "Beta||Y", 1L)
        api.failStagingAfter = api.staged.size + 1 // the first item's stage goes through, the second's fails
        setScreen()
        compose.waitUntil(timeoutMillis = UI_WAIT_MS) { compose.onAllNodesWithTag("basket_section_device").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("basket_section_device").performClick()
        compose.onNodeWithText("Car").performClick()
        compose.waitForText("Storage failed", substring = true)
        // One moved, one still where it was: every item is on exactly one of the two.
        assertEquals(listOf(listOf(2L), listOf(1L)), api.items.sortedBy { it.id }.map { it.deviceIds.toList() })
    }

    @Test
    fun aLongDeviceNameLeavesTheMarkerAndTheButtonWholeAtTheLargestFontScale() {
        server.shutdown()
        api = FakeAppApi(devices = listOf(1L to LONG_NAME, 2L to "Car"))
        server = MockWebServer().also { it.dispatcher = api; it.start() }
        api.stage(10, "Alpha||X", 1)
        setScreen(fontScale = LARGEST_FONT_SCALE)
        val send = waitForSend(LONG_NAME)
        val marker = layoutOf("this phone")
        // The marker keeps the width its text needs: one line, nothing ellipsised or cut.
        val needed = marker.multiParagraph.intrinsics.maxIntrinsicWidth
        assertEquals("the marker is on one line", 1, marker.lineCount)
        assertFalse("the marker is not ellipsised", marker.isLineEllipsized(0))
        assertTrue("the marker is ${marker.size.width}px wide, its text needs $needed", marker.size.width >= needed - 1)
        // The name gives way instead, on one line.
        assertEquals(1, layoutOf(LONG_NAME).lineCount)
        // The button is whole and on screen.
        send.assertIsDisplayed()
        val root = compose.onRoot().getUnclippedBoundsInRoot()
        assertTrue("the button ends inside the screen", send.getUnclippedBoundsInRoot().right <= root.right)
    }

    @Test
    fun howSendingWorksIsBehindTheInfoIconAtTheEndOfTheList() {
        api.stage(10, "Alpha||X", 1)
        setScreen()
        waitForText("Basket · 1 item")
        compose.onAllNodesWithText("Sending a device sends its whole section", substring = true).assertCountEquals(0)
        compose.onNodeWithContentDescription("About Basket").performScrollTo().performClick()
        compose.onNodeWithText("Sending a device sends its whole section", substring = true).assertIsDisplayed()
    }

    @Test
    fun everyRowCarriesTheSameSquareOfArt() {
        api.stage(10, "Alpha||X", 1)
        api.stage(11, "Alpha", 1, type = "artist")
        api.stage(12, "42", 1, type = "playlist")
        api.stage(13, "77", 1, type = "track")
        setScreen()
        waitForText("Basket · 4 items")
        val art = compose.onAllNodesWithTag("basket_art").fetchSemanticsNodes().map { it.boundsInRoot }
        assertEquals("one square per row", 4, art.size)
        val side = art.first().height
        art.forEach {
            assertEquals("square", it.width, it.height, 0.5f)
            assertEquals("same size in every row", side, it.height, 0.5f)
        }
        // Rows are evenly spaced, so a row with no picture is not a different height.
        val gaps = art.map { it.top }.sorted().zipWithNext { a, b -> b - a }
        gaps.forEach { assertEquals("row pitch", gaps.first(), it, 0.5f) }
    }

    @Test
    fun itemsAreGroupedOneSectionPerDeviceAndThisPhoneIsMarked() {
        api.stage(10, "Alpha||X", 1, 2)
        api.stage(11, "Alpha||Y", 2)
        setScreen()
        waitForText("Car")
        compose.onNodeWithText("Pixel").assertIsDisplayed()
        compose.onNodeWithText("this phone").assertIsDisplayed()
        compose.onAllNodesWithText("X").assertCountEquals(2) // staged for both devices: once per section
        compose.onAllNodesWithText("Y").assertCountEquals(1)
        compose.onNodeWithText("Basket · 2 items").assertIsDisplayed()
        compose.onNodeWithContentDescription("Send Car").assertIsDisplayed()
    }

    @Test
    fun anEmptyBasketSaysHowToStage() {
        setScreen()
        // The one screen someone opens because they have not found how to
        // stage: it names the gesture, since a single tap does nothing.
        waitForText("Nothing staged. Double-tap an album in the Library or on Home to add it for the device chosen at the top.")
    }

    @Test
    fun unstagingTheLastDeviceRemovesTheItem() {
        api.stage(11, "Alpha||Y", 2)
        setScreen()
        waitForText("Y")
        compose.onNodeWithContentDescription("Actions for Y").performClick()
        compose.onNodeWithText("Remove from Car").performClick()
        waitForText("Nothing staged")
        compose.onAllNodesWithText("Y").assertCountEquals(0)
        assertEquals(0, api.items.size)
    }

    @Test
    fun removingAnItemTakesItOffEveryDevice() {
        api.stage(10, "Alpha||X", 1, 2)
        setScreen()
        waitForText("Car")
        compose.onAllNodesWithContentDescription("Actions for X")[0].performClick()
        compose.onNodeWithText("Remove from basket").performClick()
        waitForText("Nothing staged")
        assertEquals(0, api.items.size)
    }

    @Test
    fun sendingAnotherDeviceReportsTheResultAndOffersNoSync() {
        api.stage(10, "Alpha||X", 2)
        api.stage(11, "Alpha||Y", 2)
        api.skippedOnSend = 1
        setScreen()
        waitForSend("Car").performClick()
        waitForText("Sent 2 selections to Car.")
        compose.onNodeWithText("1 item could not be sent and stays in the basket.", substring = true).assertIsDisplayed()
        assertEquals(listOf(listOf(2L)), api.sends)
        assertEquals(0, syncNowCalls)
        assertEquals("something was skipped: the basket stays", emptyList<Pair<String, Boolean>>(), sentAll)
    }

    @Test
    fun repeatTapsWhileTheServerIsSlowSendOnceAndTheButtonSaysItIsSending() {
        api.stage(10, "Alpha||X", 2)
        api.stage(11, "Alpha||Y", 2)
        val hold = CountDownLatch(1)
        api.holdSend = hold
        setScreen()
        val send = waitForSend("Car")
        send.performClick()
        compose.waitUntil(timeoutMillis = UI_WAIT_MS) { api.sends.isNotEmpty() }
        // The request is on its way and held: the button says so and takes no more taps.
        compose.onNodeWithTag("basket_sending", useUnmergedTree = true).assertExists()
        send.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Sending…"))
        repeat(3) { send.performClick() }
        compose.waitForIdle()
        Thread.sleep(1_000) // the time a second request would need to reach the server
        assertEquals(listOf(listOf(2L)), api.sends)
        hold.countDown()
        // Nothing left: the message goes back with the user, once.
        compose.waitUntil(timeoutMillis = UI_WAIT_MS) { sentAll.isNotEmpty() }
        assertEquals(listOf("Sent 2 selections to Car." to false), sentAll)
        compose.onNodeWithTag("basket_sending", useUnmergedTree = true).assertDoesNotExist()
        assertEquals("one tap, one request", listOf(listOf(2L)), api.sends)
    }

    @Test
    fun anotherSectionCanBeSentWhileOneIsOnItsWay() {
        api.stage(10, "Alpha||X", 2)
        api.stage(11, "Alpha||Y", 1)
        val hold = CountDownLatch(1)
        api.holdSend = hold
        setScreen()
        waitForSend("Car").performClick()
        compose.waitUntil(timeoutMillis = UI_WAIT_MS) { api.sends.size == 1 }
        waitForSend("Pixel").performClick()
        compose.waitUntil(timeoutMillis = UI_WAIT_MS) { api.sends.size == 2 }
        hold.countDown()
        assertEquals(listOf(listOf(2L), listOf(1L)), api.sends)
    }

    @Test
    fun aSendThatFailsSaysSoLeavesTheBasketAndTheButtonCanBeTappedAgain() {
        api.stage(10, "Alpha||X", 2)
        api.failSend = true
        setScreen()
        waitForSend("Car").performClick()
        compose.waitForText("Storage failed", substring = true)
        compose.onNodeWithTag("basket_sending", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(listOf(listOf(2L)), api.items.map { it.deviceIds.toList() })
        api.failSend = false
        waitForSend("Car").performClick()
        compose.waitUntil(timeoutMillis = UI_WAIT_MS) { sentAll.isNotEmpty() }
        assertEquals(listOf(listOf(2L), listOf(2L)), api.sends)
    }

    @Test
    fun sendingAnotherDeviceWithNothingLeftHandsTheMessageBack() {
        api.stage(10, "Alpha||X", 2)
        setScreen()
        waitForSend("Car").performClick()
        compose.waitUntil(timeoutMillis = 30_000) { sentAll.isNotEmpty() }
        assertEquals(listOf("Sent 1 selection to Car." to false), sentAll)
        assertEquals(0, syncNowCalls)
        // Said once, where the user goes back to: not here as well.
        compose.onAllNodesWithText("Sent 1 selection", substring = true).assertCountEquals(0)
        assertEquals("a send elsewhere leaves Home's grids alone", 0, shared.state.value.thisPhoneSelections)
    }

    @Test
    fun sendingThisPhoneWithNothingLeftStartsTheSyncAndHandsBackTheOffer() {
        api.stage(10, "Alpha||X", 1)
        api.stage(11, "Alpha||Y", 1)
        setScreen()
        waitForSend("Pixel").performClick()
        compose.waitUntil(timeoutMillis = 30_000) { sentAll.isNotEmpty() }
        assertEquals(listOf("Sent 2 selections to Pixel. The sync has started." to true), sentAll)
        assertEquals(1, syncNowCalls)
        assertEquals(0, showSyncCalls)
        assertEquals("Home reads its grids again", 1, shared.state.value.thisPhoneSelections)
    }

    @Test
    fun aHeldBackSyncStaysOnTheBasketAndSaysWhy() {
        syncBlock = R.string.sync_blocked_needs_unmetered
        api.stage(10, "Alpha||X", 1)
        setScreen()
        waitForSend("Pixel").performClick()
        waitForText("Sent 1 selection to Pixel.")
        compose.onNodeWithText("unmetered connection", substring = true).assertIsDisplayed()
        assertEquals("nothing left, but held back: the reason stays in view", emptyList<Pair<String, Boolean>>(), sentAll)
        assertEquals(0, syncNowCalls)
    }

    @Test
    fun aSendWhoseReadBackFailsStaysOnTheBasketAndSaysSo() {
        api.stage(10, "Alpha||X", 2)
        api.basketReadFailsAfterSend = true
        setScreen()
        waitForSend("Car").performClick()
        // Two messages, one after the other in either order: what was sent, and
        // that the basket could not be read back. Both must be seen.
        val wanted = listOf("Sent 1 selection to Car.", "basket read failed")
        val seen = mutableSetOf<String>()
        compose.waitUntil(timeoutMillis = 30_000) {
            wanted.filterTo(seen) { compose.onAllNodesWithText(it, substring = true).fetchSemanticsNodes().isNotEmpty() }
            seen.size == wanted.size
        }
        assertEquals(listOf(listOf(2L)), api.sends)
        assertEquals("the read-back failed: the basket stays", emptyList<Pair<String, Boolean>>(), sentAll)
        compose.onNodeWithText("Basket · 1 item").assertIsDisplayed()
    }

    @Test
    fun aSendThatLeavesAnotherDevicesSectionStaysOnTheBasket() {
        api.stage(10, "Alpha||X", 2)
        api.stage(11, "Alpha||Y", 1)
        setScreen()
        waitForSend("Car").performClick()
        waitForText("Sent 1 selection to Car.")
        waitForSend("Pixel").assertIsDisplayed() // what is left to send is still in view
        assertEquals(emptyList<Pair<String, Boolean>>(), sentAll)
    }

    @Test
    fun sendingThisPhoneStartsTheSyncAndStillSaysWhatWasSent() {
        api.stage(10, "Alpha||X", 1)
        api.stage(11, "Alpha||Y", 1)
        api.skippedOnSend = 1
        setScreen()
        waitForSend("Pixel").performClick()
        compose.waitUntil(timeoutMillis = 30_000) { syncNowCalls == 1 } // started, with nothing to accept
        assertEquals(listOf(listOf(1L)), api.sends)
        // The result is not lost to the sync: what was sent, what stays behind, and that the sync runs.
        waitForText("Sent 2 selections to Pixel.")
        compose.onNodeWithText("1 item could not be sent and stays in the basket.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("The sync has started.", substring = true).assertIsDisplayed()
        assertEquals(0, showSyncCalls) // started where the user is; the sync is shown only when asked
        compose.onNodeWithText("Show").performClick()
        compose.waitUntil(timeoutMillis = 30_000) { showSyncCalls == 1 }
        assertEquals("something was skipped: the basket stays", emptyList<Pair<String, Boolean>>(), sentAll)
    }

    @Test
    fun clearEmptiesEveryDevice() {
        api.stage(10, "Alpha||X", 1, 2)
        setScreen()
        waitForText("Clear")
        compose.onNodeWithText("Clear").performClick()
        compose.onNodeWithText("Remove everything staged, for every device? Nothing already sent is affected.").assertIsDisplayed()
        compose.onNodeWithText("Clear basket").performClick()
        waitForText("Nothing staged")
        assertEquals(0, api.items.size)
    }

    private companion object {
        const val LONG_NAME = "Pixel 9 Pro XL in the blue case with the cracked corner"
        const val LARGEST_FONT_SCALE = 2f
    }

    private fun withReplaced(json: String, body: () -> Unit) {
        runBlocking { Prefs.setPendingReplacedFiles(context, json) }
        try { body() } finally { runBlocking { Prefs.setPendingReplacedFiles(context, null) } }
    }

    private val oldCopies = """[{"relative_path":"Aphelion/Parallax/01 Apoapsis.opus","size":3000000},""" +
        """{"relative_path":"Aphelion/Parallax/02 Perihelion.opus","size":2000000}]"""

    @Test
    fun oldCopiesFromAFormatChangeAreKeptWhenThePersonSaysSo() = withReplaced(oldCopies) {
        withFolder(listOf("Aphelion/Parallax/01 Apoapsis.opus", "Aphelion/Parallax/02 Perihelion.opus")) { dir ->
            setScreen()
            compose.waitForText("2 old copies left from a format change")
            compose.onAllNodesWithText("Sync now").assertCountEquals(0) // the choice comes first
            compose.onNodeWithText("Show which").performClick()
            compose.onNodeWithTag("missing_tracks_list")
                .assertTextEquals("Aphelion/Parallax/01 Apoapsis.opus\nAphelion/Parallax/02 Perihelion.opus")
            compose.onNodeWithTag("replaced_keep").performClick()
            compose.waitForText("Kept: 2 old files. Trobar will never delete them.")
            compose.onAllNodesWithText("2 old copies left from a format change").assertCountEquals(0)
            assertTrue(java.io.File(dir, "Aphelion/Parallax/01 Apoapsis.opus").isFile)
            assertTrue(java.io.File(dir, "Aphelion/Parallax/02 Perihelion.opus").isFile)
            assertEquals(null, runBlocking { Prefs.pendingReplacedFiles(context).first() })
            assertEquals("the server is told nothing", emptyList<String>(), api.acks.toList())
            compose.onNodeWithText("Sync now").assertExists()
        }
    }

    @Test
    fun deletingOldCopiesAsksFirstAndKeepsTheNewFiles() = withReplaced(oldCopies) {
        val kept = listOf("Aphelion/Parallax/01 Apoapsis.mp3", "Aphelion/Parallax/02 Perihelion.mp3")
        withFolder(listOf("Aphelion/Parallax/01 Apoapsis.opus", "Aphelion/Parallax/02 Perihelion.opus") + kept) { dir ->
            setScreen()
            compose.waitForText("2 old copies left from a format change")
            compose.onNodeWithTag("replaced_delete").performClick()
            compose.waitForText("Delete 2 old files?")
            compose.onNodeWithText("Each track stays on this phone in its new format.").assertExists()
            compose.onNodeWithText("Cancel").performClick()
            assertTrue("nothing deleted on Cancel", java.io.File(dir, "Aphelion/Parallax/01 Apoapsis.opus").isFile)
            compose.onNodeWithTag("replaced_delete").performClick()
            compose.onNodeWithTag("replaced_delete_confirm").performClick()
            compose.waitForText("Up to date")
            assertFalse(java.io.File(dir, "Aphelion/Parallax/01 Apoapsis.opus").exists())
            assertFalse(java.io.File(dir, "Aphelion/Parallax/02 Perihelion.opus").exists())
            kept.forEach { assertTrue("$it stays", java.io.File(dir, it).isFile) }
            assertEquals("the server is told nothing", emptyList<String>(), api.acks.toList())
        }
    }

    @Test
    fun anUnreadableFolderKeepsEveryOldCopyInTheNotice() = withReplaced(oldCopies) {
        withFolder(emptyList(), readable = false) {
            setScreen()
            compose.waitForText("2 old copies left from a format change")
            compose.onNodeWithTag("replaced_delete").performClick()
            compose.onNodeWithTag("replaced_delete_confirm").performClick()
            compose.waitUntil(timeoutMillis = UI_WAIT_MS) { compose.onAllNodesWithTag("replaced_delete").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("2 old copies left from a format change").assertExists()
        }
    }

    private fun withOther(json: String, body: () -> Unit) {
        runBlocking { Prefs.setPendingOtherFiles(context, json) }
        try { body() } finally { runBlocking { Prefs.setPendingOtherFiles(context, null) } }
    }

    private val otherFiles = """[{"relative_path":"Bob Example/Quiet Harbour/01 - Low Tide.mp3","size":3000000},""" +
        """{"relative_path":"Recordings/Rehearsal take 4.m4a","size":2000000}]"""

    @Test
    fun musicTrobarDidNotPutHereIsKeptWhenThePersonSaysSo() =
        // The folder first: choosing a folder starts it afresh, offer included.
        withFolder(listOf("Bob Example/Quiet Harbour/01 - Low Tide.mp3", "Recordings/Rehearsal take 4.m4a")) { dir -> withOther(otherFiles) {
            setScreen()
            compose.waitForText("2 music files here that Trobar didn't put")
            compose.onAllNodesWithText("Sync now").assertCountEquals(0) // the choice comes first
            compose.onNodeWithText("Show which").performClick()
            compose.onNodeWithTag("missing_tracks_list")
                .assertTextEquals("Bob Example/Quiet Harbour/01 - Low Tide.mp3\nRecordings/Rehearsal take 4.m4a")
            compose.onNodeWithTag("other_keep").performClick()
            compose.waitForText("Kept: 2 files. Trobar will never list them again.")
            assertTrue(java.io.File(dir, "Recordings/Rehearsal take 4.m4a").isFile)
            assertEquals(null, runBlocking { Prefs.pendingOtherFiles(context).first() })
            assertEquals("the server is told nothing", emptyList<String>(), api.acks.toList())
            compose.onNodeWithText("Sync now").assertExists()
        }
    }

    @Test
    fun deletingMusicTrobarDidNotPutHereAsksFirst() =
        // The folder first: choosing a folder starts it afresh, offer included.
        withFolder(listOf("Bob Example/Quiet Harbour/01 - Low Tide.mp3", "Recordings/Rehearsal take 4.m4a")) { dir -> withOther(otherFiles) {
            setScreen()
            compose.waitForText("2 music files here that Trobar didn't put")
            compose.onNodeWithTag("other_delete").performClick()
            compose.waitForText("Delete 2 files?")
            compose.onNodeWithText("Cancel").performClick()
            assertTrue("nothing deleted on Cancel", java.io.File(dir, "Recordings/Rehearsal take 4.m4a").isFile)
            compose.onNodeWithTag("other_delete").performClick()
            compose.onNodeWithTag("other_delete_confirm").performClick()
            compose.waitForText("Up to date")
            assertFalse(java.io.File(dir, "Bob Example/Quiet Harbour/01 - Low Tide.mp3").exists())
            assertFalse(java.io.File(dir, "Recordings/Rehearsal take 4.m4a").exists())
        }
    }

    private val oneLockedCopy = """[{"relative_path":"Aphelion/Parallax/01 Apoapsis.opus","size":3000000},""" +
        """{"relative_path":"Locked/Album/03 Held.opus","size":2000000}]"""

    @Test
    fun anOldCopyThatCantBeDeletedStaysInTheNoticeAndTheOtherGoes() = withReplaced(oneLockedCopy) {
        withFolder(listOf("Aphelion/Parallax/01 Apoapsis.opus", "Locked/Album/03 Held.opus")) { dir ->
            // The test runs as the app's own user, not as root: a folder it
            // can't write keeps the file in it.
            val locked = java.io.File(dir, "Locked/Album")
            assertTrue(locked.setWritable(false, false))
            try {
                setScreen()
                compose.waitForText("2 old copies left from a format change")
                compose.onNodeWithTag("replaced_delete").performClick()
                compose.onNodeWithTag("replaced_delete_confirm").performClick()
                compose.waitForText("1 old copy left from a format change")
                assertFalse("the one that could be deleted is", java.io.File(dir, "Aphelion/Parallax/01 Apoapsis.opus").exists())
                assertTrue("the one that couldn't is still there", java.io.File(dir, "Locked/Album/03 Held.opus").isFile)
            } finally {
                locked.setWritable(true, false)
            }
        }
    }
}
