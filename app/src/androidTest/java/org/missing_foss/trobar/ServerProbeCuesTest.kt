// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
// The shell's server probe runs again when the app's own requests say its
// result is out of date: an answer while it says unreachable, no answer while
// it says the server answers. Requests to another server, and a probe the
// server answered with an error, start nothing.

package org.missing_foss.trobar

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ServerProbeCuesTest {
    @get:Rule
    val compose = composeRule()

    private val servers = mutableListOf<MockWebServer>()
    private val probesAsked = AtomicInteger()
    private lateinit var probe: ServerProbe

    @After
    fun tearDown() {
        servers.forEach { it.shutdown() }
    }

    /** A server that answers the probe with [infoCode] (or drops the
     * connection, for [NO_ANSWER]) and anything else with 200. */
    private fun server(port: Int = 0, infoCode: Int = 200): MockWebServer = MockWebServer().also {
        it.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path?.startsWith("/api/device/info") == true) probesAsked.incrementAndGet()
                if (request.path?.startsWith("/api/device/info") == true && infoCode == NO_ANSWER) {
                    return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                }
                return if (request.path?.startsWith("/api/device/info") == true && infoCode == 200) {
                    MockResponse().setResponseCode(200).setBody(
                        """{"name": "Alice's phone", "max_size_bytes": null, "device_type": "phone", "source_of_truth": "server"}""",
                    )
                } else if (request.path?.startsWith("/api/device/info") == true) {
                    MockResponse().setResponseCode(infoCode).setBody("""{"error": "broken"}""")
                } else {
                    MockResponse().setResponseCode(200).setBody("{}")
                }
            }
        }
        it.start(port)
        servers += it
    }

    private fun showProbe(serverUrl: String) {
        val pairing = Prefs.Pairing(serverUrl = serverUrl, token = "test-token")
        compose.setContent { probe = rememberServerProbe(pairing) }
    }

    private fun waitFor(state: ConnState) {
        compose.waitUntil(timeoutMillis = 15_000) { probe.state == state && probe.settledKey == probe.key }
    }

    /** Settled, and still settled once the first network cue has come and gone. */
    private fun settledAt(state: ConnState): Int {
        waitFor(state)
        Thread.sleep(QUIET_MS)
        waitFor(state)
        return probe.key
    }

    /** A screen's own request, through the app's one client. True if answered. */
    private fun screenRequest(url: HttpUrl): Boolean = try {
        TrobarHttp.client.newCall(Request.Builder().url(url).build()).execute().use { true }
    } catch (e: IOException) {
        false
    }

    @Test
    fun aScreensAnswerTakesTheUnreachableLineAway() {
        val gone = server()
        val port = gone.port
        val serverUrl = gone.url("/").toString()
        gone.shutdown()
        showProbe(serverUrl)
        settledAt(ConnState.UNREACHABLE)
        val back = server(port)
        assertTrue("the screen's request is answered", screenRequest(back.url("/api/app/dashboard")))
        waitFor(ConnState.OK)
    }

    @Test
    fun onlyAProbeThatFindsTheServerAnsweringGivesItsKey() {
        // Home loads again on this key: a probe that settles unreachable
        // must give none.
        val gone = server()
        val goneUrl = gone.url("/").toString()
        gone.shutdown()
        showProbe(goneUrl)
        settledAt(ConnState.UNREACHABLE)
        assertNull("no key for an unreachable server", probe.answeredKey)
    }

    @Test
    fun aProbeThatFindsTheServerGivesItsOwnKey() {
        val up = server()
        showProbe(up.url("/").toString())
        val key = settledAt(ConnState.OK)
        assertEquals(key, probe.answeredKey)
    }

    @Test
    fun aScreenRequestWithNoAnswerBringsTheLine() {
        val up = server()
        showProbe(up.url("/").toString())
        settledAt(ConnState.OK)
        val url = up.url("/api/app/dashboard")
        up.shutdown()
        assertFalse("the screen's request gets no answer", screenRequest(url))
        waitFor(ConnState.UNREACHABLE)
    }

    @Test
    fun anAnswerFromAnotherServerStartsNothing() {
        val gone = server()
        val serverUrl = gone.url("/").toString()
        gone.shutdown()
        showProbe(serverUrl)
        val key = settledAt(ConnState.UNREACHABLE)
        val elsewhere = server()
        assertTrue(screenRequest(elsewhere.url("/cover.jpg")))
        Thread.sleep(QUIET_MS)
        compose.waitForIdle()
        assertEquals("no probe for another server's answer", key, probe.key)
        assertEquals(ConnState.UNREACHABLE, probe.state)
    }

    @Test
    fun aProbeAnsweredWithAnErrorIsNotRunAgainByEachAnswer() {
        val broken = server(infoCode = 500)
        showProbe(broken.url("/").toString())
        settledAt(ConnState.UNREACHABLE)
        val asked = probesAsked.get()
        assertTrue(screenRequest(broken.url("/api/app/dashboard")))
        // Longer than the gap a cue that starts a probe makes the next wait.
        // That gap is the effect's delay, on the test's own clock: sleeping
        // alone never ends it, so the clock is moved along with real time.
        repeat(WINDOW_STEPS) {
            compose.mainClock.advanceTimeBy(STEP_MS)
            Thread.sleep(STEP_MS)
        }
        compose.waitForIdle()
        assertEquals("an answer does not undo a probe that was answered", asked, probesAsked.get())
    }

    @Test
    fun answersWhileTheProbeGetsNoneStartAtMostOneProbePerGap() {
        // The probe never gets an answer, every screen request does: each
        // answer finds the probe unanswered and would start another, so only
        // the gap between probes keeps them from running back to back.
        val flaky = server(infoCode = NO_ANSWER)
        showProbe(flaky.url("/").toString())
        val before = settledAt(ConnState.UNREACHABLE)
        assertTrue(probe.unanswered)
        repeat(BURST_STEPS) {
            assertTrue("the screen's request is answered", screenRequest(flaky.url("/api/app/dashboard")))
            compose.mainClock.advanceTimeBy(BURST_STEP_MS)
            Thread.sleep(BURST_STEP_MS)
        }
        compose.waitForIdle()
        val started = probe.key - before
        val gaps = BURST_STEPS * BURST_STEP_MS / RECHECK_GAP_MS
        assertTrue("answers start probes at all ($started)", started >= 1)
        assertTrue("at most one probe per gap: $started in $gaps gaps", started <= gaps + 1)
    }

    private companion object {
        const val NO_ANSWER = 0
        const val BURST_STEPS = 40
        const val BURST_STEP_MS = 100L
        /** The shell's gap between two probes a cue starts. */
        const val RECHECK_GAP_MS = 2_000L
        const val QUIET_MS = 1_500L
        const val WINDOW_STEPS = 10
        const val STEP_MS = 500L
    }
}

/** When each cue starts a probe, without a composition. */
@RunWith(AndroidJUnit4::class)
class ServerProbeRulesTest {
    @Test
    fun theNetworkBackChecksAgainOnlyAnUnreachableServerAndOnlyOnce() {
        val probe = ServerProbe()
        probe.settle(run = 0, found = ConnState.OK)
        assertFalse(probe.onNetworkBack())
        probe.settle(run = 0, found = ConnState.UNREACHABLE, noAnswer = true)
        assertTrue(probe.onNetworkBack())
        assertFalse("one probe at a time", probe.onNetworkBack())
        assertFalse("one probe at a time", probe.onAnswer())
        probe.settle(run = probe.key, found = ConnState.UNAUTHORIZED)
        assertFalse("a refusal is not a network problem", probe.onNetworkBack())
    }

    @Test
    fun noAnswerChecksAgainOnlyAServerSaidToAnswer() {
        val probe = ServerProbe()
        probe.settle(run = 0, found = ConnState.NEEDS_LOCAL_NETWORK)
        assertFalse(probe.onNoAnswer())
        probe.settle(run = 0, found = ConnState.UNREACHABLE, noAnswer = true)
        assertFalse(probe.onNoAnswer())
        probe.settle(run = 0, found = ConnState.OK)
        assertTrue(probe.onNoAnswer())
    }
}
