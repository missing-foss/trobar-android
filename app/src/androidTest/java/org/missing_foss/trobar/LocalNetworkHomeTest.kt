// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
// Home and the App API gate on Android 17 without the local-network
// permission, for a server on the local network: nothing is asked of the
// server (a request would only run into the connect timeout), and nothing
// is shown but what the shell's banner says. And a Home load that fails with
// no answer at all says so in the app's words, never with the transport's
// message, which names the host, its addresses and the ports.
//
// The permission is faked through LocalLocalNetworkAccess: revoking the real
// one kills the app's process, and the instrumentation with it. Granting it
// is the fake turning true, then the activity coming back to the front, as
// it does from Android's dialog or its settings page.

package org.missing_foss.trobar

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class LocalNetworkHomeTest {
    @get:Rule
    val compose = androidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var server: MockWebServer
    @Volatile private var granted = false
    private val asked = CopyOnWriteArrayList<String>()
    private val widgets = mapOf<String, Widget>("library" to StatsTestWidget("library"))

    /** Android 17, a local server, and the permission as [granted] says. */
    private fun access(allowed: Boolean): LocalNetworkAccess {
        granted = allowed
        return LocalNetworkAccess(applies = { true }, allowedNow = { granted }, hostIsLocal = { true })
    }

    /** The permission granted in Android's dialog: back to the front. */
    private fun grantAndReturn() {
        granted = true
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    }

    @Before
    fun startServer() {
        runBlocking { Prefs.clearAppApi(context) }
        val api = FakeDashboardApi()
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request.path.orEmpty()
                return api.dispatch(request)
            }
        }
        server.start()
    }

    @After
    fun stopServer() {
        server.shutdown()
    }

    private fun pairing() = Prefs.Pairing(serverUrl = server.url("/").toString(), token = "test-token")

    /** Home as the app builds it: its view model from its own factory. */
    private fun setHome(access: LocalNetworkAccess, pairing: Prefs.Pairing = pairing(), answeredProbe: () -> Int? = { null }) {
        val shared = testAppState(context, pairing)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLocalNetworkAccess provides access) {
                    HomeScreen(
                        pairing = pairing, nav = HomeNavigation({}, {}, {}), shared = shared, widgets = widgets,
                        answeredProbe = answeredProbe(),
                    )
                }
            }
        }
    }

    @Test
    fun withoutThePermissionHomeAsksNothingAndShowsNoError() {
        setHome(access(allowed = false))
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithTag("home_waiting_for_local_network").fetchSemanticsNodes().isNotEmpty()
        }
        // Long enough for a load that was going to be made to reach the server.
        Thread.sleep(2_000)
        compose.waitForIdle()
        assertEquals("nothing asked of the server", emptyList<String>(), asked.filter { it.startsWith("/api/app/") })
        compose.onNodeWithTag("home_waiting_for_local_network").assertIsDisplayed()
        assertTrue(
            "no unreachable message",
            compose.onAllNodesWithText(context.getString(R.string.app_api_unreachable)).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun grantedOnReturnHomeLoads() {
        setHome(access(allowed = false))
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithTag("home_waiting_for_local_network").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue("nothing asked before the grant", asked.none { it.startsWith("/api/app/") })
        grantAndReturn()
        compose.waitUntil(timeoutMillis = 30_000) { asked.any { it.startsWith("/api/app/") } }
    }

    @Test
    fun withThePermissionHomeLoads() {
        setHome(access(allowed = true))
        compose.waitUntil(timeoutMillis = 30_000) { asked.any { it.startsWith("/api/app/") } }
        assertTrue(compose.onAllNodesWithTag("home_waiting_for_local_network").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun aLoadWithNoAnswerLeavesItToTheShellsLine() {
        // A server that is gone: the connection is refused at once. The
        // shell's line says so; Home says nothing of its own on top of it,
        // and nothing anywhere names the address or the port.
        val pairing = pairing()
        val port = server.port.toString()
        server.shutdown()
        setHome(access(allowed = true), pairing)
        // A refused connection fails at once: a snackbar would show within
        // this, and stay longer than one poll.
        val unreachable = context.getString(R.string.app_api_unreachable)
        repeat(NO_MESSAGE_POLLS) {
            Thread.sleep(POLL_MS)
            compose.waitForIdle()
            assertTrue("no message of Home's own", compose.onAllNodesWithText(unreachable).fetchSemanticsNodes().isEmpty())
        }
        assertTrue(
            "no text with the server's port",
            compose.onAllNodesWithText(port, substring = true).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun aLoadWithNoAnswerRunsAgainOnceAProbeFindsTheServer() {
        // A blip: Home's load gets no answer, then the shell's next probe
        // finds the server answering. Home loads again, once: that load
        // worked, so a later probe that answers loads nothing more.
        val pairing = pairing()
        val port = server.port
        server.shutdown()
        var probe by mutableStateOf<Int?>(0)
        setHome(access(allowed = true), pairing, answeredProbe = { probe })
        // The first load has failed: give it as long as the no-message test does.
        Thread.sleep(NO_MESSAGE_POLLS * POLL_MS)
        compose.waitForIdle()
        val back = MockWebServer()
        val api = FakeDashboardApi()
        back.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request.path.orEmpty()
                return api.dispatch(request)
            }
        }
        back.start(port)
        try {
            Thread.sleep(2_000)
            compose.waitForIdle()
            assertTrue("nothing loads again before a probe answers", asked.none { it.startsWith("/api/app/") })
            probe = 1
            compose.waitUntil(timeoutMillis = 30_000) { asked.any { it.startsWith("/api/app/dashboard") } }
            Thread.sleep(2_000)
            compose.waitForIdle()
            val loads = asked.count { it.startsWith("/api/app/dashboard") }
            probe = 2
            Thread.sleep(2_000)
            compose.waitForIdle()
            assertEquals("no load after the reload worked", loads, asked.count { it.startsWith("/api/app/dashboard") })
        } finally {
            back.shutdown()
        }
    }

    @Test
    fun aProbeThatAnswersAfterALoadThatWorkedLoadsNothingAgain() {
        var probe by mutableStateOf<Int?>(0)
        setHome(access(allowed = true), answeredProbe = { probe })
        compose.waitUntil(timeoutMillis = 30_000) { asked.any { it.startsWith("/api/app/dashboard") } }
        Thread.sleep(2_000)
        compose.waitForIdle()
        val loads = asked.count { it.startsWith("/api/app/dashboard") }
        probe = 1
        Thread.sleep(2_000)
        compose.waitForIdle()
        assertEquals("no load after one that worked", loads, asked.count { it.startsWith("/api/app/dashboard") })
    }

    @Test
    fun withoutThePermissionTheGateDoesNotProbe() {
        val pairing = pairing()
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLocalNetworkAccess provides access(allowed = false)) {
                    AppApiGate(pairing) { Text("GATED CONTENT") }
                }
            }
        }
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithTag("gate_waiting_for_local_network").fetchSemanticsNodes().isNotEmpty()
        }
        Thread.sleep(2_000)
        compose.waitForIdle()
        assertEquals("no probe", emptyList<String>(), asked.filter { it.startsWith("/api/device/info") })
    }

    @Test
    fun grantedOnReturnTheGateProbes() {
        val pairing = pairing()
        val access = access(allowed = false)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLocalNetworkAccess provides access) {
                    AppApiGate(pairing) { Text("GATED CONTENT") }
                }
            }
        }
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithTag("gate_waiting_for_local_network").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue("no probe before the grant", asked.none { it.startsWith("/api/device/info") })
        grantAndReturn()
        compose.waitUntil(timeoutMillis = 30_000) { asked.any { it.startsWith("/api/device/info") } }
    }

    private companion object {
        const val NO_MESSAGE_POLLS = 25
        const val POLL_MS = 200L
    }
}

/** The fixed texts, against each kind of failure. */
@RunWith(AndroidJUnit4::class)
class HomeLoadFailureTest {
    private val text: (Int) -> String = { "res:$it" }

    @Test
    fun anHttpErrorKeepsItsOwnMessage() {
        assertEquals("Le serveur dit non", homeLoadFailure(ServerErrorException("Le serveur dit non", 500), text))
        assertEquals("Refusé", homeLoadFailure(UnauthorizedException("Refusé"), text))
    }

    @Test
    fun anUnreadableAnswerGetsAFixedText() {
        assertEquals("res:${R.string.home_load_unreadable}", homeLoadFailure(org.json.JSONException("Value <html>"), text))
    }

    @Test
    fun noAnswerSaysNothingOfHomesOwn() {
        val refused = java.net.ConnectException("failed to connect to /192.0.2.1 (port 5000) after 15000ms")
        assertNull("the shell's line says it", homeLoadFailure(refused, text))
        assertNull(homeLoadFailure(java.net.SocketTimeoutException("timeout"), text))
    }

    @Test
    fun theAppsOwnFailuresAreNeverNoAnswer() {
        val answers = listOf(
            ServerErrorException("broken", 500),
            UnauthorizedException("refused"),
            RangeNotSatisfiableException("range"),
            PlaysRefusedException("plays refused"),
            SyncMessageException("the server's message"),
            StorageException("card full", java.io.IOException("ENOSPC")),
        )
        for (e in answers) assertFalse("${e::class.simpleName} is an answer or the phone's own failure", gotNoAnswer(e))
        assertTrue(gotNoAnswer(java.net.ConnectException("refused")))
        assertTrue(gotNoAnswer(java.net.SocketTimeoutException("timeout")))
    }
}
