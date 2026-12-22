// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Sync now's question about the tracks deleted from the phone: one choice
 * per album, Sync tells the server and starts the sync, Not now starts it
 * leaving them alone. */
@RunWith(AndroidJUnit4::class)
class MissingAskScreenTest {
    @get:Rule
    val compose = androidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var server: MockWebServer
    private val starts = AtomicInteger(0)
    private val leavingStarts = AtomicInteger(0)
    private val done = AtomicInteger(0)

    // Two albums by made-up artists: three tracks, then one.
    private val tracks = listOf(
        11L to "Bob Lenoir/Night Trains/01 - Platform.flac",
        12L to "Alice Martin/Harbour Lights/01 - Pier.flac",
        13L to "Alice Martin/Harbour Lights/02 - Buoy.flac",
        14L to "Alice Martin/Harbour Lights/03 - Gulls.flac",
    )

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        setPending(tracks)
    }

    private fun setPending(tracks: List<Pair<Long, String>>) = runBlocking {
        Prefs.setPendingMissingTracks(context, JSONArray().apply {
            tracks.forEach { (id, path) -> put(JSONObject().put("track_id", id).put("relative_path", path)) }
        }.toString())
    }

    @After
    fun tearDown() {
        server.shutdown()
        runBlocking {
            Prefs.setPendingMissingTracks(context, null)
            Prefs.setMissingQuestion(context, null)
        }
    }

    private fun setScreen(fromNotification: Boolean = false, widthDp: Int? = null, fontScale: Float? = null, french: Boolean = false) {
        val pairing = Prefs.Pairing(serverUrl = server.url("/").toString(), token = "test-token")
        compose.setContent {
            val base = LocalContext.current
            val config = Configuration(base.resources.configuration).apply { if (french) setLocale(Locale.FRENCH) }
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalContext provides base.createConfigurationContext(config),
                LocalConfiguration provides config,
                LocalDensity provides Density(density.density, fontScale ?: density.fontScale),
                LocalManualSync provides ManualSync(
                    start = { starts.incrementAndGet() },
                    startLeavingMissing = { leavingStarts.incrementAndGet() },
                    blockedBy = { null },
                ),
            ) {
                MaterialTheme {
                    Box(if (widthDp != null) Modifier.requiredWidth(widthDp.dp) else Modifier) {
                        MissingAskScreen(pairing = pairing, fromNotification = fromNotification, onDone = { done.incrementAndGet() })
                    }
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTagPrefix("missing_ask_album_")).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun hasTestTagPrefix(prefix: String) = androidx.compose.ui.test.SemanticsMatcher("tag starts with $prefix") {
        it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { null }?.startsWith(prefix) == true
    }

    @Test
    fun albumsAreListedByArtistWithTheirTrackCounts() {
        setScreen()
        compose.onNodeWithText("4 tracks this phone syncs are no longer in the sync folder. What should Trobar do with them?").assertIsDisplayed()
        // Alice Martin's album comes first, then Bob Lenoir's.
        compose.onNodeWithText("Harbour Lights").assertIsDisplayed()
        compose.onNodeWithText("Alice Martin · 3 tracks").assertIsDisplayed()
        compose.onNodeWithTag("missing_ask_album_0_again").assertIsDisplayed()
        compose.onNodeWithText("Bob Lenoir · 1 track").assertIsDisplayed()
    }

    // The library's names, kept from the server's changes: the folder has
    // « - » where the title has « : ».
    @Test
    fun anAlbumReadsAsTheLibraryNamesIt() {
        runBlocking {
            Prefs.setPendingMissingTracks(context, JSONArray().put(
                JSONObject().put("track_id", 21).put("relative_path", "Alice Martin/Now 42 - Live/01 - One.flac")
                    .put("album", "Now 42: Live").put("album_artist", "Alice Martin & Band"),
            ).toString())
        }
        setScreen()
        compose.onNodeWithText("Now 42: Live").assertIsDisplayed()
        compose.onNodeWithText("Alice Martin & Band · 1 track").assertIsDisplayed()
        compose.onAllNodesWithText("Now 42 - Live").assertCountEquals(0)
    }

    @Test
    fun twoAlbumsHaveARowForEveryAlbumAndOneEach() {
        setScreen()
        compose.onNodeWithText("Every album").assertIsDisplayed()
        compose.onNodeWithTag("missing_ask_all_again").assertIsDisplayed()
        compose.onNodeWithTag("missing_ask_album_0_again").assertExists()
        compose.onNodeWithTag("missing_ask_album_1_again").assertExists()
        compose.onNodeWithTag("missing_ask_album_2_again").assertDoesNotExist()
    }

    @Test
    fun oneAlbumHasItsOwnRowOnly() {
        setPending(tracks.filter { it.second.startsWith("Alice Martin/") })
        server.enqueue(MockResponse().setBody("""{"status": "ok"}"""))
        setScreen()
        // A row for every album would say the same as the album's own.
        compose.onNodeWithText("Every album").assertDoesNotExist()
        compose.onNodeWithTag("missing_ask_all_again").assertDoesNotExist()
        compose.onNodeWithText("Harbour Lights").assertIsDisplayed()
        compose.onNodeWithTag("missing_ask_album_1_again").assertDoesNotExist()
        compose.onNodeWithTag("missing_ask_sync").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("missing_ask_album_0_remove").performScrollTo().performClick()
        compose.onNodeWithTag("missing_ask_sync").performScrollTo().performClick()
        compose.waitUntil(5_000) { done.get() == 1 }
        assertEquals("""{"redownload":[],"exclude":[12,13,14]}""", server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8())
    }

    // « Retirer de la synchro » was cut to « Retirer de la »: the choices
    // now wrap between words. On the narrowest phone at the largest text
    // size « Retélécharger » can't fit half the row, so the two stack
    // rather than split it; every word whole, and they still answer.
    @Test
    fun inFrenchBothChoicesReadInFullOnTheNarrowestPhoneAtTheLargestTextSize() {
        server.enqueue(MockResponse().setBody("""{"status": "ok"}"""))
        setScreen(widthDp = NARROWEST_PHONE_DP, fontScale = LARGEST_FONT_SCALE, french = true)
        assertChoicesReadInFull()
        // Stacked, the buttons carry the choice themselves: a screen reader
        // hears which one is chosen, and that they are one choice of two.
        val again = compose.onNodeWithTag("missing_ask_album_0_again")
        val remove = compose.onNodeWithTag("missing_ask_album_0_remove")
        again.performScrollTo().performClick()
        again.assertIsSelected()
        remove.assertIsNotSelected()
        remove.performScrollTo().performClick()
        remove.assertIsSelected()
        again.assertIsNotSelected()
        listOf(again, remove).forEach { it.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)) }
        compose.onNodeWithTag("missing_ask_all_remove").performScrollTo().performClick()
        compose.onNodeWithTag("missing_ask_sync").performScrollTo().performClick()
        compose.waitUntil(5_000) { done.get() == 1 }
        assertEquals("""{"redownload":[],"exclude":[12,13,14,11]}""", server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8())
    }

    @Test
    fun inFrenchBothChoicesSitSideBySideOnOneLineOnACommonPhone() {
        setScreen(widthDp = COMMON_PHONE_DP, fontScale = 1f, french = true)
        assertChoicesReadInFull()
        layoutsOf("Retirer de la synchro").forEach { assertEquals(1, it.lineCount) }
        val again = compose.onNodeWithTag("missing_ask_album_0_again").fetchSemanticsNode().boundsInRoot
        val remove = compose.onNodeWithTag("missing_ask_album_0_remove").fetchSemanticsNode().boundsInRoot
        // Side by side: the second starts past the middle of the first (they
        // share a border, and a row centres them, so edges and tops differ).
        assertTrue("side by side: $again then $remove", remove.left > again.center.x && remove.top < again.bottom)
    }

    // Side by side, a label longer than half the row wraps between its
    // words: « Retirer de la synchro » used to stop at « Retirer de la ».
    @Test
    fun inFrenchTheChoicesWrapSideBySideAtALargerTextSize() {
        setScreen(widthDp = SMALL_PHONE_DP, fontScale = LARGER_FONT_SCALE, french = true)
        assertChoicesReadInFull()
        layoutsOf("Retirer de la synchro").forEach { assertTrue("wraps: ${it.lineCount} line(s)", it.lineCount > 1) }
        val again = compose.onNodeWithTag("missing_ask_album_0_again").fetchSemanticsNode().boundsInRoot
        val remove = compose.onNodeWithTag("missing_ask_album_0_remove").fetchSemanticsNode().boundsInRoot
        // Side by side: the second starts past the middle of the first (they
        // share a border, and a row centres them, so edges and tops differ).
        assertTrue("side by side: $again then $remove", remove.left > again.center.x && remove.top < again.bottom)
    }

    private fun assertChoicesReadInFull() {
        for (label in listOf("Retirer de la synchro", "Retélécharger")) {
            val layouts = layoutsOf(label)
            // The row for every album, then one per album.
            assertEquals(label, 3, layouts.size)
            layouts.forEach { layout ->
                // Not hasVisualOverflow: centred text lays its paragraph out at the
                // full width given, wider than the node, which reads as overflow.
                val widest = (0 until layout.lineCount).maxOf { layout.getLineRight(it) - layout.getLineLeft(it) }
                assertTrue("« $label » is cut off: line $widest px in ${layout.size.width} px", widest <= layout.size.width + 0.5f)
                assertTrue("« $label » is cut off below", !layout.didOverflowHeight)
                for (line in 0 until layout.lineCount - 1) {
                    val end = layout.getLineEnd(line)
                    assertTrue("« $label » is split mid-word at $end", label[end - 1] == ' ' || label.getOrNull(end) == ' ')
                }
            }
        }
    }

    private fun layoutsOf(text: String): List<TextLayoutResult> =
        compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().map { node ->
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
            layouts.single()
        }

    @Test
    fun syncStaysOffUntilEveryAlbumHasAnAnswer() {
        setScreen()
        compose.onNodeWithTag("missing_ask_sync").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("missing_ask_album_0_again").performScrollTo().performClick()
        compose.onNodeWithTag("missing_ask_sync").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("missing_ask_album_1_remove").performScrollTo().performClick()
        compose.onNodeWithTag("missing_ask_sync").performScrollTo().assertIsEnabled()
    }

    @Test
    fun syncTellsTheServerAlbumByAlbumThenStartsTheSync() {
        server.enqueue(MockResponse().setBody("""{"status": "ok"}"""))
        setScreen()
        compose.onNodeWithTag("missing_ask_album_0_again").performScrollTo().performClick()
        compose.onNodeWithTag("missing_ask_album_1_remove").performScrollTo().performClick()
        compose.onNodeWithText("Removed from the sync for this phone only. Trobar won't download them again here.").assertIsDisplayed()
        compose.onNodeWithTag("missing_ask_sync").performScrollTo().performClick()
        compose.waitUntil(5_000) { done.get() == 1 }

        val request = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("/api/device/missing-tracks", request.path)
        assertEquals("""{"redownload":[12,13,14],"exclude":[11]}""", request.body.readUtf8())
        assertEquals(1, starts.get())
        assertEquals(0, leavingStarts.get())
        assertNull("the answered list goes", runBlocking { Prefs.pendingMissingTracks(context).first() })
    }

    @Test
    fun everyAlbumSetsThemAll() {
        server.enqueue(MockResponse().setBody("""{"status": "ok"}"""))
        setScreen()
        compose.onNodeWithTag("missing_ask_all_remove").performClick()
        compose.onNodeWithTag("missing_ask_sync").performScrollTo().performClick()
        compose.waitUntil(5_000) { done.get() == 1 }
        assertEquals("""{"redownload":[],"exclude":[12,13,14,11]}""", server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8())
    }

    @Test
    fun aRefusedAnswerSaysSoStartsNothingAndKeepsTheList() {
        server.enqueue(MockResponse().setResponseCode(500))
        setScreen()
        compose.onNodeWithTag("missing_ask_all_again").performClick()
        compose.onNodeWithTag("missing_ask_sync").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTagPrefix("missing_ask_error")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, starts.get())
        assertEquals(0, done.get())
        assertFalse("the list stays", runBlocking { Prefs.pendingMissingTracks(context).first() }.isNullOrEmpty())
        compose.onNodeWithTag("missing_ask_sync").performScrollTo().assertIsEnabled()
    }

    @Test
    fun notNowStartsTheSyncLeavingThemAloneAndTellsTheServerNothing() {
        setScreen()
        compose.onNodeWithTag("missing_ask_not_now").performScrollTo().performClick()
        compose.waitUntil(5_000) { done.get() == 1 }
        assertEquals(1, leavingStarts.get())
        assertEquals(0, starts.get())
        assertEquals(0, server.requestCount)
        assertFalse("the list stays for next time", runBlocking { Prefs.pendingMissingTracks(context).first() }.isNullOrEmpty())
    }

    /** Answered meanwhile (the list went): the screen goes, and starts nothing. */
    @Test
    fun aListAnsweredElsewhereClosesTheScreen() {
        setScreen()
        runBlocking { Prefs.setPendingMissingTracks(context, null) }
        compose.waitUntil(5_000) { done.get() == 1 }
        assertEquals(0, starts.get())
        assertEquals(0, leavingStarts.get())
    }

    @Test
    fun backIsNotNow() {
        setScreen()
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitUntil(5_000) { done.get() == 1 }
        assertEquals(1, leavingStarts.get())
        assertEquals(0, starts.get())
    }

    /** The worker's stop sets the flag; the shell opens the question once
     * and clears it. */
    @Test
    fun theQuestionOpensOnceSyncNowHasStoppedToAsk() {
        compose.setContent {
            val nav = rememberNavController()
            NavHost(nav, startDestination = "under") {
                composable("under") { Text("under") }
                composable(
                    Routes.MISSING_ASK,
                    arguments = listOf(androidx.navigation.navArgument(Routes.MISSING_ASK_FROM) { defaultValue = "none" }),
                ) { Text("asked from " + it.arguments?.getString(Routes.MISSING_ASK_FROM)) }
            }
            TakeMissingQuestion(nav, ready = true)
        }
        compose.onNodeWithText("under").assertIsDisplayed()
        runBlocking { SyncWorker.askAboutMissing(context, listOf(TrackRef(11, tracks[0].second, 10))) }
        compose.waitUntil(5_000) { compose.onAllNodes(androidx.compose.ui.test.hasText("asked from sync_now")).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(5_000) { runBlocking { Prefs.missingQuestion(context).first() == null } }
        assertEquals(listOf(tracks[0].second), parsePendingMissing(runBlocking { Prefs.pendingMissingTracks(context).first() }).map { it.relativePath })
    }

    /** The notification's tap opens the same question, as the notification's. */
    @Test
    fun theNotificationsTapOpensTheQuestionAsTheNotifications() {
        compose.setContent {
            val nav = rememberNavController()
            NavHost(nav, startDestination = "under") {
                composable("under") { Text("under") }
                composable(
                    Routes.MISSING_ASK,
                    arguments = listOf(androidx.navigation.navArgument(Routes.MISSING_ASK_FROM) { defaultValue = "none" }),
                ) { Text("asked from " + it.arguments?.getString(Routes.MISSING_ASK_FROM)) }
            }
            TakeMissingQuestion(nav, ready = true)
        }
        compose.onNodeWithText("under").assertIsDisplayed()
        runBlocking { Prefs.setMissingQuestion(context, Prefs.MISSING_FROM_NOTIFICATION) }
        compose.waitUntil(5_000) { compose.onAllNodes(androidx.compose.ui.test.hasText("asked from notification")).fetchSemanticsNodes().isNotEmpty() }
    }

    /** From the notification: the files wait for the answer, Apply and sync
     * does what Sync does, there is no Not now, and back starts nothing. */
    @Test
    fun fromTheNotificationApplyAndSyncAndBackStartsNothing() {
        setScreen(fromNotification = true)
        compose.onNodeWithText("These files wait for your answer: nothing is downloaded again or removed until then.").assertIsDisplayed()
        compose.onAllNodes(hasTestTagPrefix("missing_ask_not_now")).assertCountEquals(0)
        compose.onNodeWithTag("missing_ask_sync").performScrollTo().assertTextEquals("Apply and sync")
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitUntil(5_000) { done.get() == 1 }
        assertEquals(0, leavingStarts.get())
        assertEquals(0, starts.get())
        assertEquals(0, server.requestCount)
    }

    private companion object {
        const val NARROWEST_PHONE_DP = 320 // the smallest width Android's compatibility definition allows a phone
        const val LARGEST_FONT_SCALE = 2f
        const val COMMON_PHONE_DP = 390
        const val SMALL_PHONE_DP = 360
        const val LARGER_FONT_SCALE = 1.3f
    }
}
