// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.Manifest
import android.app.NotificationManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/** The server's notifications in the app: the two switches, Home's card and
 * the Android notifications posted at sync. The server is faked through
 * the seams; made-up notifications only. */
@RunWith(AndroidJUnit4::class)
class ServerNotificationsUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val pairing = Prefs.Pairing(serverUrl = "https://music.example/", token = "test-token")
    private val mine = ServerNotification("invite:4", "4", "info", "bob shares a Tidal playlist with you", "Accept it on your Profile.", "/#/profile")
    private val job = ServerNotification("job:12", "12", "error", "A background task failed", "", "/#/status")
    private val list = ServerNotifications(listOf(mine), listOf(job))
    private val originalFetch = ServerNotificationPoster.fetch

    @Before
    fun reset() = runBlocking {
        Prefs.setServerNotificationsShown(context, false)
        Prefs.setServerNotificationsSent(context, emptySet())
        Prefs.setAppApi(context, APP_API_NOTIFICATIONS)
        context.getSystemService(NotificationManager::class.java).cancelAll()
    }

    @After
    fun restore() {
        ServerNotificationPoster.fetch = originalFetch
        runBlocking { Prefs.setServerNotificationsShown(context, false) }
    }

    // Settings

    private fun showSettings() {
        compose.setContent {
            CompositionLocalProvider(LocalNotificationAccess provides NotificationAccess(allowedNow = { true }, openSettings = {})) {
                MaterialTheme { ServerNotificationsScreen(pairing = pairing, onBack = {}) }
            }
        }
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithTag("server_notifications_shown").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun bothAreOffByDefaultAndTheSecondOnlyShowsInsideTheFirst() {
        showSettings()
        compose.onNodeWithTag("server_notifications_shown").assertIsOff()
        assertTrue(compose.onAllNodesWithTag("server_notifications_posted").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("server_notifications_shown").performClick()
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithTag("server_notifications_posted").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("server_notifications_posted").assertIsOff()
        compose.onNodeWithTag("server_notifications_posted").performClick()
        compose.waitUntil(UI_WAIT_MS) { runBlocking { Prefs.serverNotificationsPosted(context).first() } }
        compose.onNodeWithTag("server_notifications_posted").assertIsOn()
    }

    @Test
    fun turningTheFirstOffTurnsTheSecondOff() {
        runBlocking { Prefs.setServerNotificationsShown(context, true); Prefs.setServerNotificationsPosted(context, true) }
        showSettings()
        compose.onNodeWithTag("server_notifications_shown").performClick()
        compose.waitUntil(UI_WAIT_MS) { runBlocking { !Prefs.serverNotificationsShown(context).first() } }
        runBlocking { Prefs.setServerNotificationsShown(context, true) }
        // Turned on again, posting stays off until chosen again.
        assertFalse(runBlocking { Prefs.serverNotificationsPosted(context).first() })
    }

    // Home's card

    private val opened = CopyOnWriteArrayList<String>()
    private val dismissed = CopyOnWriteArrayList<String>()

    private fun showCard(serverList: ServerNotifications = list) {
        val source = ServerNotificationsSource(
            load = { _, _ -> serverList },
            dismiss = { _, _, n -> dismissed += n.id },
            open = { _, url -> opened += url },
        )
        compose.setContent {
            MaterialTheme {
                val holder = rememberServerNotifications(pairing, source)
                if (holder.notes.all.isNotEmpty()) ServerNotificationsCard(holder)
            }
        }
    }

    private fun waitForCard() =
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodes(hasTestTag("server_notifications_card")).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun theCardShowsBothGroupsAndOpensThePageInTheBrowser() {
        runBlocking { Prefs.setServerNotificationsShown(context, true) }
        showCard()
        waitForCard()
        compose.onNodeWithText(mine.title).assertExists()
        compose.onNodeWithText(job.title).performClick()
        compose.waitUntil(UI_WAIT_MS) { opened.isNotEmpty() }
        assertEquals(listOf("https://music.example/#/status"), opened.toList())
    }

    @Test
    fun dismissingHidesItAndTellsTheServer() {
        runBlocking { Prefs.setServerNotificationsShown(context, true) }
        showCard(ServerNotifications(listOf(mine), emptyList()))
        waitForCard()
        compose.onNodeWithTag("server_notification_dismiss").performClick()
        compose.waitUntil(UI_WAIT_MS) { dismissed.isNotEmpty() }
        assertEquals(listOf("invite:4|4"), dismissed.toList())
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodes(hasTestTag("server_notifications_card")).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun aDismissalTheServerRefusesComesBack() {
        runBlocking { Prefs.setServerNotificationsShown(context, true) }
        var refused = 0
        val source = ServerNotificationsSource(
            load = { _, _ -> ServerNotifications(listOf(mine), emptyList()) },
            dismiss = { _, _, _ -> refused++; throw java.io.IOException("refused") },
            open = { _, _ -> },
        )
        compose.setContent {
            MaterialTheme {
                val holder = rememberServerNotifications(pairing, source)
                if (holder.notes.all.isNotEmpty()) ServerNotificationsCard(holder)
            }
        }
        waitForCard()
        compose.onNodeWithTag("server_notification_dismiss").performClick()
        compose.waitUntil(UI_WAIT_MS) { refused == 1 }
        // Reloaded from the server, which still lists it.
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText(mine.title).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun noCardWhileTheSettingIsOffOrTheServerIsOlder() {
        showCard()
        compose.waitForIdle()
        Thread.sleep(500)
        assertTrue(compose.onAllNodes(hasTestTag("server_notifications_card")).fetchSemanticsNodes().isEmpty())
        runBlocking { Prefs.setAppApi(context, APP_API_NOTIFICATIONS - 1); Prefs.setServerNotificationsShown(context, true) }
        compose.waitForIdle()
        Thread.sleep(500)
        assertTrue(compose.onAllNodes(hasTestTag("server_notifications_card")).fetchSemanticsNodes().isEmpty())
    }

    // Posted at sync

    private fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun posted(): List<String> =
        context.getSystemService(NotificationManager::class.java).activeNotifications
            .filter { it.notification.channelId == ServerNotificationPoster.CHANNEL_ID }
            .map { it.notification.extras.getString("android.title").orEmpty() }

    @Test
    fun aSyncPostsEachNewOneOnce() = runBlocking {
        allowNotifications()
        ServerNotificationPoster.fetch = { _, _ -> list }
        Prefs.setServerNotificationsShown(context, true)
        Prefs.setServerNotificationsPosted(context, true)
        assertEquals(2, ServerNotificationPoster.afterSync(context, pairing))
        assertEquals(setOf(mine.title, job.title), posted().toSet())
        assertEquals(0, ServerNotificationPoster.afterSync(context, pairing))
    }

    @Test
    fun nothingIsPostedWhenOffOrOnAnOlderServer() = runBlocking {
        allowNotifications()
        var asked = 0
        ServerNotificationPoster.fetch = { _, _ -> asked++; list }
        Prefs.setServerNotificationsShown(context, true)
        assertEquals(0, ServerNotificationPoster.afterSync(context, pairing))
        Prefs.setServerNotificationsPosted(context, true)
        Prefs.setAppApi(context, APP_API_NOTIFICATIONS - 1)
        assertEquals(0, ServerNotificationPoster.afterSync(context, pairing))
        assertEquals(0, asked)
        assertTrue(posted().isEmpty())
    }
}
