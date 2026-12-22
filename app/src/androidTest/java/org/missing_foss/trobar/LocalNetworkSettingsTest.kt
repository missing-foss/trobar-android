// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Settings row for Android 17's local-network permission: shown only when
 * the permission applies and the server is on the local network, and saying
 * whether it is allowed. Faked through LocalLocalNetworkAccess, as the
 * notification row is, so it runs on any Android version.
 */
@RunWith(AndroidJUnit4::class)
class LocalNetworkSettingsTest {
    @get:Rule
    val compose = androidComposeRule<ComponentActivity>()

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(
            """{"name": "Test Phone", "max_size_bytes": null, "device_type": "phone", "source_of_truth": "server"}"""))
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun setScreen(applies: Boolean, local: Boolean, allowed: Boolean) {
        compose.setContent {
            CompositionLocalProvider(
                LocalNotificationAccess provides NotificationAccess(allowedNow = { false }, openSettings = {}),
                LocalLocalNetworkAccess provides LocalNetworkAccess(
                    applies = { applies }, allowedNow = { allowed }, hostIsLocal = { local },
                ),
            ) { MaterialTheme {
                SettingsScreen(
                    pairing = Prefs.Pairing(serverUrl = server.url("/").toString(), token = "test-token"),
                    treeUri = "content://com.android.externalstorage.documents/tree/primary%3ATrobarTest",
                    nav = SettingsNav(onOpenAbout = {}),
                    onServerUrlChanged = {},
                    onFolderChanged = {},
                    onUnpair = {},
                )
            } }
        }
        compose.waitUntil(timeoutMillis = UI_WAIT_MS) {
            compose.onAllNodes(hasTestTag("server_owned_settings")).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun inRow(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(hasTestTag("local_network_row")))

    private fun waitForRow() = compose.waitUntil(timeoutMillis = UI_WAIT_MS) {
        compose.onAllNodes(hasTestTag("local_network_row")).fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun notAllowedSaysSoAndWhatItIsFor() {
        setScreen(applies = true, local = true, allowed = false)
        waitForRow()
        compose.onNodeWithTag("local_network_row").performScrollTo()
        inRow("Local network access").assertExists()
        inRow("Not allowed").assertExists()
        inRow("Needed to reach a server on your home network. Not needed for a server on the internet.").assertExists()
    }

    @Test
    fun allowedSaysAllowed() {
        setScreen(applies = true, local = true, allowed = true)
        waitForRow()
        compose.onNodeWithTag("local_network_row").performScrollTo()
        inRow("Allowed").assertExists()
        inRow("Not allowed").assertDoesNotExist()
    }

    @Test
    fun noRowForAServerOnTheInternet() {
        setScreen(applies = true, local = false, allowed = false)
        compose.waitForIdle()
        compose.onNodeWithTag("local_network_row").assertDoesNotExist()
    }

    @Test
    fun noRowBeforeAndroid17() {
        setScreen(applies = false, local = true, allowed = false)
        compose.waitForIdle()
        compose.onNodeWithTag("local_network_row").assertDoesNotExist()
    }
}
