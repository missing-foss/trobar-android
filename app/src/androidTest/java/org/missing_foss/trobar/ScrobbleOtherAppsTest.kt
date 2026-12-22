// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.ParcelFileDescriptor
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/** Scrobbling other apps: what a media session's metadata becomes, and the
 * screen with and without notification access. Made-up apps and plays. */
@RunWith(AndroidJUnit4::class)
class ScrobbleOtherAppsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var server: MockWebServer
    private val app = "com.example.riverwave"
    private val listener = "${context.packageName}/${ScrobbleListenerService::class.java.name}"

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command))
            .use { it.readBytes().decodeToString() }

    private fun access(allowed: Boolean) {
        shell("cmd notification ${if (allowed) "allow_listener" else "disallow_listener"} $listener")
        // The secure setting the screen reads follows the command.
        val deadline = System.currentTimeMillis() + ACCESS_WAIT_MS
        while (ScrobbleListenerService.allowed(context) != allowed && System.currentTimeMillis() < deadline) Thread.sleep(POLL_MS)
        assertEquals(allowed, ScrobbleListenerService.allowed(context))
    }

    @Before
    fun setUp() = runBlocking {
        server = MockWebServer().scripted()
        server.start()
        ScrobbleSettings.clear(context)
        OtherAppPlayQueue.of(context).clear()
    }

    @After
    fun tearDown() = runBlocking {
        access(false)
        server.shutdown()
        ScrobbleSettings.clear(context)
        OtherAppPlayQueue.of(context).clear()
    }

    private fun show(level: Int, scrobblers: List<String> = emptyList(), fromFile: Boolean = false) {
        runBlocking { Prefs.setAppApi(context, level) }
        val pairing = Prefs.Pairing(server.url("/").toString(), "test-token")
        compose.setContent {
            MaterialTheme { ScrobbleOtherAppsScreen(pairing = pairing, onBack = {}, installedScrobblers = scrobblers, fromFile = fromFile) }
        }
    }

    private fun plays(keep: Boolean) = MockResponse().setResponseCode(200).setBody(
        """{"keep": $keep, "services": {
            "maloja": {"on": false, "ready": false, "error": null},
            "listenbrainz": {"on": true, "ready": true, "error": null},
            "lastfm": {"on": true, "ready": true, "error": "unreachable"}}}""",
    )

    /** The answer of a level-11 server: [keep], ListenBrainz set up and
     * [listenbrainzOn], Maloja not set up. */
    private fun switchable(keep: Boolean, listenbrainzOn: Boolean) = MockResponse().setResponseCode(200).setBody(
        """{"keep": $keep, "services": {
            "maloja": {"on": false, "ready": false, "error": null},
            "listenbrainz": {"on": $listenbrainzOn, "ready": true, "error": null},
            "lastfm": {"on": false, "ready": false, "error": null}}}""",
    )

    private fun noneSetUp(keep: Boolean) = MockResponse().setResponseCode(200).setBody(
        """{"keep": $keep, "services": {
            "maloja": {"on": false, "ready": false, "error": null},
            "listenbrainz": {"on": false, "ready": false, "error": null},
            "lastfm": {"on": false, "ready": false, "error": null}}}""",
    )

    /** Opens the screen on a level-11 server answering [first], and takes
     * the screen's read. */
    private fun showSwitchable(first: MockResponse, until: String) {
        access(true)
        server.enqueue(first)
        show(APP_API_SWITCH_PLAYS)
        compose.waitUntil(WAIT_MS) { compose.onAllNodesWithTagCount(until) == 1 }
        val read = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("GET", read.method)
    }

    private fun takePatch(): String {
        val req = server.takeRequest(WAIT_MS, TimeUnit.MILLISECONDS)!!
        assertEquals("PATCH", req.method)
        assertEquals("/api/app/plays", req.path)
        return req.body.readUtf8()
    }

    // What a session says

    @Test
    fun aSessionItemTakesArtistTitleAlbumLengthTypeAndGenre() {
        val m = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Aurelio Benedetti")
            .putString(MediaMetadata.METADATA_KEY_TITLE, "Cantabile")
            .putString(MediaMetadata.METADATA_KEY_ALBUM, "Piano Diaries")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 200_000)
            .putLong(MEDIA_TYPE_KEY, 3)
            .putString(MediaMetadata.METADATA_KEY_GENRE, "Folk")
            .build()
        assertEquals(SessionItem("Aurelio Benedetti", "Cantabile", "Piano Diaries", 200_000, 3, "Folk"), sessionItem(m))
    }

    @Test
    fun withoutAnArtistTheAlbumArtistAndWithoutATitleNothing() {
        val albumArtist = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST, "Aurelio Benedetti")
            .putString(MediaMetadata.METADATA_KEY_TITLE, "Cantabile")
            .build()
        val item = sessionItem(albumArtist)
        assertEquals("Aurelio Benedetti", item?.artist)
        assertNull("no type key is no type", item?.mediaType)
        assertNull("no length is unknown", item?.durationMs)
        val noTitle = MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_ARTIST, "Aurelio Benedetti").build()
        assertNull(sessionItem(noTitle))
    }

    // What the listener does with a session

    private val playing = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f).build()
    private val song = MediaMetadata.Builder()
        .putString(MediaMetadata.METADATA_KEY_ARTIST, "Aurelio Benedetti")
        .putString(MediaMetadata.METADATA_KEY_TITLE, "Cantabile")
        .putLong(MediaMetadata.METADATA_KEY_DURATION, 200_000)
        .build()

    /** Feeds one playing session [on] or off, then lets 10 minutes pass:
     * how often the metadata was read, how often playing was noted, and
     * what the tracker counted. */
    private fun feedAndWait(on: Boolean): Triple<Int, Int, OtherAppPlay?> {
        var clock = 1_000_000L
        val tracker = PlayTracker("Riverwave", { true }, now = { clock })
        var reads = 0
        var seen = 0
        feedSession(on, playing, { reads++; song }, tracker) { seen++ }
        clock += 10 * 60_000L
        return Triple(reads, seen, tracker.tick())
    }

    @Test
    fun anAppLeftOffIsOnlyNotedAsPlayingAndWhatItPlaysIsNeverRead() {
        val (reads, seen, counted) = feedAndWait(on = false)
        assertEquals("metadata of an app left off is never read", 0, reads)
        assertEquals(1, seen)
        assertNull("nothing reaches its tracker", counted)
    }

    @Test
    fun anAppSwitchedOnIsReadAndCounts() {
        val (reads, seen, counted) = feedAndWait(on = true)
        assertEquals(1, reads)
        assertEquals(1, seen)
        assertNotNull(counted)
    }

    /** A session as the listener builds it for [app], with [appsOn]
     * switched on: one playing change, then 10 minutes. */
    private fun followAndWait(appsOn: Set<String>): Triple<Int, Int, OtherAppPlay?> {
        var clock = 1_000_000L
        var reads = 0
        var seen = 0
        val session = SessionFeed(app, { appsOn }, { playing }, { reads++; song }, PlayTracker("Riverwave", { true }, now = { clock })) { seen++ }
        session.feed()
        clock += 10 * 60_000L
        return Triple(reads, seen, session.tracker.tick())
    }

    @Test
    fun aSessionOfAnAppLeftOffNeverReadsWhatItPlays() {
        val (reads, seen, counted) = followAndWait(appsOn = setOf("com.example.other"))
        assertEquals("metadata of an app left off is never read", 0, reads)
        assertEquals(1, seen)
        assertNull(counted)
    }

    @Test
    fun aSessionOfAnAppSwitchedOnReadsAndCounts() {
        val (reads, _, counted) = followAndWait(appsOn = setOf(app, "com.example.other"))
        assertEquals(1, reads)
        assertNotNull(counted)
    }

    // The screen

    @Test
    fun aKnownScrobblerInstalledGetsTheDoubleCountingWarning() {
        access(true)
        show(APP_API_PLAYS_BY_METADATA, scrobblers = listOf("Pano Scrobbler"))
        compose.waitUntil(WAIT_MS) { compose.onAllNodesWithTagCount("scrobble_double") == 1 }
        compose.onNodeWithText(context.getString(R.string.scrobble_double_warning, "Pano Scrobbler")).assertExists()
    }

    @Test
    fun withNoKnownScrobblerThereIsNoWarning() {
        access(true)
        show(APP_API_PLAYS_BY_METADATA)
        compose.waitUntil(WAIT_MS) { compose.onAllNodesWithTagCount("scrobble_music_only") == 1 }
        assertEquals(0, compose.onAllNodesWithTagCount("scrobble_double"))
    }

    @Test
    fun withoutAccessOnlyTheOptInShows() {
        access(false)
        runBlocking { ScrobbleSettings.noteSeen(context, app, System.currentTimeMillis()) }
        show(APP_API_PLAYS_BY_METADATA)
        compose.onNodeWithTag("scrobble_allow").assertExists()
        compose.onNodeWithTag("scrobble_app_$app").assertDoesNotExist()
        assertEquals(0, server.requestCount)
    }

    @Test
    fun theOptInSaysAndroidsWarningFirstAndFoldsTheDetails() {
        access(false)
        show(APP_API_PLAYS_BY_METADATA)
        compose.onNodeWithText(context.getString(R.string.scrobble_optin_android_claims)).assertExists()
        compose.onNodeWithText(context.getString(R.string.scrobble_optin_reads)).assertDoesNotExist()
        compose.onNodeWithTag("scrobble_optin_details").performClick()
        compose.onNodeWithText(context.getString(R.string.scrobble_optin_reads)).assertExists()
        compose.onNodeWithText(context.getString(R.string.scrobble_optin_never_2)).assertExists()
        compose.onNodeWithTag("scrobble_optin_details").performClick()
        compose.onNodeWithText(context.getString(R.string.scrobble_optin_reads)).assertDoesNotExist()
    }

    @Test
    fun theOptInSaysAndroidAlsoListsSettingsThatTrobarDoesNotUse() {
        access(false)
        show(APP_API_PLAYS_BY_METADATA)
        compose.onNodeWithTag("scrobble_optin_android_settings")
            .assertTextEquals(context.getString(R.string.scrobble_optin_android_settings))
    }

    @Test
    fun theOpenedFoldIsBroughtIntoView() {
        access(false)
        // The steps for a greyed switch make the card long: the fold sits at
        // the bottom of the screen once scrolled to.
        show(APP_API_PLAYS_BY_METADATA, fromFile = true)
        compose.onNodeWithTag("scrobble_optin_details").performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.scrobble_optin_reads_label)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.scrobble_optin_android_warning)).assertIsDisplayed()
    }

    @Test
    fun theFoldKeepsItsChevronWhenItsLabelWraps() {
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(NARROW_DP.dp)) {
                    OptIn(nothingSent = null, fromFile = false, onAllow = {}, openProfile = {}, openAppInfo = {})
                }
            }
        }
        compose.onNode(androidx.compose.ui.test.hasTestTag("scrobble_optin_details_chevron"), true).assertWidthIsEqualTo(CHEVRON_DP.dp)
    }

    @Test
    fun withoutAccessAnAccountThatKeepsNoPlaysIsToldAndTheButtonStaysUsable() {
        access(false)
        server.enqueue(plays(keep = false))
        show(APP_API_WHERE_PLAYS_GO)
        compose.waitUntil(WAIT_MS) { compose.onAllNodesWithTagCount("scrobble_optin_keep_off") == 1 }
        assertEquals("/api/app/plays", server.takeRequest().path)
        compose.onNodeWithTag("scrobble_optin_no_service").assertDoesNotExist()
        compose.onNodeWithTag("scrobble_allow").assertIsEnabled()
    }

    @Test
    fun withoutAccessAnAccountWithNoServiceOnIsToldAndTheButtonStaysUsable() {
        access(false)
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"keep": true, "services": {
                    "maloja": {"on": false, "ready": false, "error": null},
                    "listenbrainz": {"on": false, "ready": true, "error": null}}}""",
            ),
        )
        show(APP_API_WHERE_PLAYS_GO)
        compose.waitUntil(WAIT_MS) { compose.onAllNodesWithTagCount("scrobble_optin_no_service") == 1 }
        compose.onNodeWithTag("scrobble_optin_keep_off").assertDoesNotExist()
        compose.onNodeWithTag("scrobble_allow").assertIsEnabled()
    }

    @Test
    fun anInstallFromAFileGetsTheStepsForTheGreyedSwitch() {
        access(false)
        show(APP_API_PLAYS_BY_METADATA, fromFile = true)
        compose.onNodeWithTag("scrobble_locked_help").assertExists()
        compose.onNodeWithTag("scrobble_open_app_info").assertExists()
    }

    @Test
    fun anInstallFromAStoreGetsNoSteps() {
        access(false)
        show(APP_API_PLAYS_BY_METADATA, fromFile = false)
        compose.onNodeWithTag("scrobble_allow").assertExists()
        compose.onNodeWithTag("scrobble_locked_help").assertDoesNotExist()
    }

    @Test
    fun anAppSeenPlayingIsListedOffAndItsSwitchTurnsItOn() {
        access(true)
        runBlocking { ScrobbleSettings.noteSeen(context, app, System.currentTimeMillis(), counted = true) }
        show(APP_API_PLAYS_BY_METADATA)
        compose.waitUntil(WAIT_MS) { compose.onAllNodesWithTagCount("scrobble_app_$app") == 1 }
        compose.onNodeWithTag("scrobble_app_$app").assertIsOff().performClick()
        compose.waitUntil(WAIT_MS) { runBlocking { app in ScrobbleSettings.appsOn(context).first() } }
        compose.onNodeWithTag("scrobble_app_$app").assertIsOn()
    }

    @Test
    fun theShareStartsAtSeventyAndATapStoresTheNewOne() {
        access(true)
        show(APP_API_PLAYS_BY_METADATA)
        compose.waitUntil(WAIT_MS) { compose.onAllNodesWithTagCount("scrobble_percent_70") == 1 }
        compose.onNodeWithTag("scrobble_percent_70").assertIsSelected()
        compose.onNodeWithText(context.getString(R.string.scrobble_percent_rule, 70)).assertExists()
        compose.onNodeWithTag("scrobble_percent_90").assertIsNotSelected().performClick()
        compose.waitUntil(WAIT_MS) { runBlocking { ScrobbleSettings.percent(context).first() } == 90 }
        compose.onNodeWithTag("scrobble_percent_90").assertIsSelected()
        compose.onNodeWithTag("scrobble_percent_70").assertIsNotSelected()
        compose.onNodeWithText(context.getString(R.string.scrobble_percent_rule, 90)).assertExists()
    }

    @Test
    fun anInstalledAppShowsItsOwnIconAndAHiddenOneTheGenericIcon() {
        access(true)
        val installed = context.packageName
        runBlocking {
            ScrobbleSettings.noteSeen(context, installed, System.currentTimeMillis())
            ScrobbleSettings.noteSeen(context, app, System.currentTimeMillis())
        }
        show(APP_API_PLAYS_BY_METADATA)
        compose.waitUntil(WAIT_MS) { compose.onAllNodesWithTagCount("scrobble_app_$app") == 1 }
        compose.onNodeWithTag("scrobble_app_icon_$installed", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("scrobble_app_icon_$app", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun anAccountThatKeepsNoPlaysIsToldAndTheServicesShowAsTheServerSays() {
        access(true)
        server.enqueue(plays(keep = false))
        show(APP_API_WHERE_PLAYS_GO)
        compose.waitUntil(WAIT_MS) { compose.onAllNodesWithTagCount("scrobble_keep_off") == 1 }
        assertEquals("/api/app/plays", server.takeRequest().path)
        compose.onNodeWithTag("scrobble_service_listenbrainz").assertExists()
        compose.onNodeWithText(context.getString(R.string.scrobble_service_on)).assertExists()
        compose.onNodeWithText(context.getString(R.string.scrobble_service_failing)).assertExists()
        compose.onNodeWithText(context.getString(R.string.scrobble_service_off)).assertExists()
    }

    @Test
    fun anAccountThatKeepsPlaysHasNoNotice() {
        access(true)
        server.enqueue(plays(keep = true))
        show(APP_API_WHERE_PLAYS_GO)
        compose.waitUntil(WAIT_MS) { compose.onAllNodesWithTagCount("scrobble_service_listenbrainz") == 1 }
        compose.onNodeWithTag("scrobble_keep_off").assertDoesNotExist()
    }

    @Test
    fun anOlderServerIsNotAskedAndTheScreenSaysSo() {
        access(true)
        show(APP_API_WHERE_PLAYS_GO - 1)
        compose.onNodeWithText(context.getString(R.string.scrobble_services_unknown)).assertExists()
        compose.onNodeWithTag("scrobble_keep_off").assertDoesNotExist()
        assertEquals(0, server.requestCount)
    }

    // From App API 11 the screen switches them itself

    @Test
    fun aServiceSetUpIsASwitchAndOneNotSetUpIsLeftOut() {
        showSwitchable(switchable(keep = true, listenbrainzOn = false), until = "scrobble_service_listenbrainz")
        compose.onNodeWithTag("scrobble_service_listenbrainz").assertIsOff()
        compose.onNodeWithTag("scrobble_service_maloja").assertDoesNotExist()
        compose.onNodeWithTag("scrobble_service_lastfm").assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.scrobble_services_connect_more)).assertExists()

        server.enqueue(switchable(keep = true, listenbrainzOn = true))
        compose.onNodeWithTag("scrobble_service_listenbrainz").performClick()
        assertEquals("""{"services":{"listenbrainz":{"on":true}}}""", takePatch())
        compose.waitUntil(WAIT_MS) { runCatching { compose.onNodeWithTag("scrobble_service_listenbrainz").assertIsOn() }.isSuccess }
    }

    @Test
    fun withNoServiceSetUpKeepPlaysIsStillASwitch() {
        showSwitchable(noneSetUp(keep = true), until = "scrobble_keep")
        compose.onNodeWithText(context.getString(R.string.scrobble_services_none)).assertExists()
        compose.onNodeWithText(context.getString(R.string.scrobble_services_connect)).assertExists()
        compose.onNodeWithTag("scrobble_keep").assertIsOn()
    }

    @Test
    fun keepPlaysOffAsksFirstAndCancelSendsNothing() {
        showSwitchable(switchable(keep = true, listenbrainzOn = true), until = "scrobble_keep")
        compose.onNodeWithTag("scrobble_keep").performClick()
        compose.onNodeWithTag("scrobble_keep_confirm").assertExists()
        compose.onNodeWithText(context.getString(R.string.cancel_button)).performClick()
        compose.onNodeWithTag("scrobble_keep_confirm").assertDoesNotExist()
        compose.onNodeWithTag("scrobble_keep").assertIsOn()
        compose.waitForIdle()
        assertEquals(1, server.requestCount)

        server.enqueue(switchable(keep = false, listenbrainzOn = true))
        compose.onNodeWithTag("scrobble_keep").performClick()
        compose.onNodeWithText(context.getString(R.string.scrobble_keep_stop_button)).performClick()
        assertEquals("""{"keep":false}""", takePatch())
        compose.waitUntil(WAIT_MS) { compose.onAllNodesWithTagCount("scrobble_keep_off") == 1 }
        compose.onNodeWithTag("scrobble_keep").assertIsOff()
    }

    @Test
    fun theKeepOffNoticeTurnsKeepingOnWithoutAsking() {
        showSwitchable(switchable(keep = false, listenbrainzOn = true), until = "scrobble_keep_off")
        compose.onNodeWithText(context.getString(R.string.scrobble_keep_off_tap)).assertExists()
        server.enqueue(switchable(keep = true, listenbrainzOn = true))
        compose.onNodeWithTag("scrobble_keep_off").performClick()
        compose.onNodeWithTag("scrobble_keep_confirm").assertDoesNotExist()
        assertEquals("""{"keep":true}""", takePatch())
        compose.waitUntil(WAIT_MS) { compose.onAllNodesWithTagCount("scrobble_keep_off") == 0 }
        compose.onNodeWithTag("scrobble_keep").assertIsOn()
    }

    @Test
    fun aRefusedSwitchShowsTheServersMessageAndStaysAsItWas() {
        showSwitchable(switchable(keep = true, listenbrainzOn = false), until = "scrobble_service_listenbrainz")
        server.enqueue(MockResponse().setResponseCode(409).setBody("""{"error": "Add its details first."}"""))
        compose.onNodeWithTag("scrobble_service_listenbrainz").performClick()
        takePatch()
        compose.waitUntil(WAIT_MS) { compose.onAllNodesWithTagCount("scrobble_write_error") == 1 }
        compose.onNodeWithText("Add its details first.").assertExists()
        compose.onNodeWithTag("scrobble_service_listenbrainz").assertIsOff()
    }

    @Test
    fun whileAChangeIsOnItsWayTheSwitchesWaitAndASecondTapSendsNothing() {
        showSwitchable(switchable(keep = true, listenbrainzOn = false), until = "scrobble_service_listenbrainz")
        server.enqueue(switchable(keep = true, listenbrainzOn = true).setBodyDelay(SLOW_MS, TimeUnit.MILLISECONDS))
        compose.onNodeWithTag("scrobble_service_listenbrainz").performClick()
        compose.waitUntil(WAIT_MS) { runCatching { compose.onNodeWithTag("scrobble_keep").assertIsNotEnabled() }.isSuccess }
        compose.onNodeWithTag("scrobble_service_listenbrainz").assertIsNotEnabled()
        compose.onNodeWithTag("scrobble_service_listenbrainz").performClick()
        compose.waitUntil(WAIT_MS + SLOW_MS) { runCatching { compose.onNodeWithTag("scrobble_service_listenbrainz").assertIsOn() }.isSuccess }
        compose.onNodeWithTag("scrobble_service_listenbrainz").assertIsEnabled()
        assertEquals(2, server.requestCount)
    }

    @Test
    fun theKeepOffNoticeTappedWhileAChangeIsOnItsWaySendsNothing() {
        showSwitchable(switchable(keep = false, listenbrainzOn = false), until = "scrobble_keep_off")
        server.enqueue(switchable(keep = false, listenbrainzOn = true).setBodyDelay(SLOW_MS, TimeUnit.MILLISECONDS))
        compose.onNodeWithTag("scrobble_service_listenbrainz").performClick()
        compose.waitUntil(WAIT_MS) { runCatching { compose.onNodeWithTag("scrobble_keep").assertIsNotEnabled() }.isSuccess }
        // The notice is a card, not a switch: it stays tappable, and the
        // screen itself must refuse a second change.
        compose.onNodeWithTag("scrobble_keep_off").performClick()
        compose.waitUntil(WAIT_MS + SLOW_MS) { runCatching { compose.onNodeWithTag("scrobble_service_listenbrainz").assertIsOn() }.isSuccess }
        compose.waitForIdle()
        assertEquals(2, server.requestCount)
        compose.onNodeWithTag("scrobble_keep_off").assertExists()
    }

    @Test
    fun belowLevel11TheServicesStayReadOnlyAndKeepPlaysIsNotOnTheScreen() {
        access(true)
        server.enqueue(switchable(keep = false, listenbrainzOn = true))
        show(APP_API_SWITCH_PLAYS - 1)
        compose.waitUntil(WAIT_MS) { compose.onAllNodesWithTagCount("scrobble_keep_off") == 1 }
        compose.onNodeWithText(context.getString(R.string.scrobble_keep_off)).assertExists()
        compose.onNodeWithText(context.getString(R.string.scrobble_services_change)).assertExists()
        compose.onNodeWithTag("scrobble_keep").assertDoesNotExist()
        compose.onNodeWithTag("scrobble_service_maloja").assertExists()
    }

    @Test
    fun playsWaitingAreCounted() {
        access(true)
        OtherAppPlayQueue.of(context).add(OtherAppPlay("Aurelio Benedetti", "Etude 1", null, "Riverwave", 1_764_900_000L))
        show(APP_API_PLAYS_BY_METADATA)
        compose.waitUntil(WAIT_MS) { compose.onAllNodesWithTagCount("scrobble_waiting") == 1 }
    }

    private fun androidx.compose.ui.test.junit4.ComposeTestRule.onAllNodesWithTagCount(tag: String): Int =
        onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().size

    private companion object {
        const val WAIT_MS = 5_000L
        const val ACCESS_WAIT_MS = 5_000L
        const val POLL_MS = 100L
        const val SLOW_MS = 1_500L
        // Narrow enough that the fold's label wraps in English.
        const val NARROW_DP = 200
        const val CHEVRON_DP = 24
    }
}
