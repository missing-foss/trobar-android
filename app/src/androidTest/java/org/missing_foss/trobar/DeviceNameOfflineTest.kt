// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
// Settings' "This device" without the server: the name last read from it,
// kept on the phone, or a sentence saying it isn't known yet; never « … ».
// The name is kept by every read of the device's info (Settings' own and
// the shell's probe) and forgotten with the pairing.

package org.missing_foss.trobar

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceNameOfflineTest {
    @get:Rule
    val compose = composeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var server: MockWebServer
    private val dummyTreeUri = "content://com.android.externalstorage.documents/tree/primary%3ATrobarTest"

    private fun info(name: String) = MockResponse().setResponseCode(200).setBody(
        """{"name": "$name", "max_size_bytes": null, "device_type": "phone", "source_of_truth": "server"}""",
    )

    private fun storedName(): String? = runBlocking { Prefs.deviceName(context).first() }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        runBlocking { Prefs.clearDeviceName(context) }
    }

    @After
    fun tearDown() {
        server.shutdown()
        runBlocking { Prefs.clearDeviceName(context) }
    }

    private fun setSettings(pairing: Prefs.Pairing) {
        compose.setContent {
            MaterialTheme {
                SettingsScreen(
                    pairing = pairing,
                    treeUri = dummyTreeUri,
                    nav = SettingsNav(onOpenAbout = {}),
                    onServerUrlChanged = {},
                    onFolderChanged = {},
                    onUnpair = {},
                )
            }
        }
    }

    private fun pairing() = Prefs.Pairing(serverUrl = server.url("/").toString(), token = "test-token")

    private fun nameShown(text: String) {
        compose.waitUntil(timeoutMillis = 15_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("this_device_name").assertTextEquals(text)
    }

    @Test
    fun settingsKeepsTheNameItReads() {
        server.enqueue(info("Alice's phone"))
        setSettings(pairing())
        nameShown("Alice's phone")
        compose.waitUntil(timeoutMillis = 5_000) { storedName() == "Alice's phone" }
    }

    @Test
    fun withoutTheServerSettingsShowsTheNameLastRead() {
        runBlocking { Prefs.setDeviceName(context, "Alice's phone") }
        val pairing = pairing()
        server.shutdown()
        setSettings(pairing)
        nameShown("Alice's phone")
    }

    @Test
    fun withoutTheServerAndNoNameReadItSaysSo() {
        val pairing = pairing()
        server.shutdown()
        setSettings(pairing)
        nameShown(context.getString(R.string.device_name_unknown))
        assertTrue(compose.onAllNodesWithText("…").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun theShellsProbeKeepsTheNameToo() {
        server.enqueue(info("Bob's tablet"))
        val pairing = pairing()
        compose.setContent { rememberServerProbe(pairing) }
        compose.waitUntil(timeoutMillis = 15_000) { storedName() == "Bob's tablet" }
    }

    @Test
    fun theNameGoesWithThePairing() {
        runBlocking {
            Prefs.setDeviceName(context, "Alice's phone")
            Prefs.setPairing(context, "https://music.example", "another-token")
        }
        assertNull("a new pairing forgets the old name", storedName())
        runBlocking {
            Prefs.setDeviceName(context, "Alice's phone")
            Prefs.clearPairing(context)
        }
        assertNull("unpairing forgets it", storedName())
    }
}
