// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
// TrobarImage against a real MockWebServer: the picture renders, the device
// credential goes to the paired server and to no other host, a refused
// request shows the fallback once rather than retrying in a loop, and a
// picture already in memory shows at once in a larger slot.

package org.missing_foss.trobar

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.compose.AsyncImagePainter
import coil3.decode.DataSource
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrobarImageTest {
    @get:Rule
    val compose = composeRule()

    private lateinit var server: MockWebServer
    private lateinit var foreign: MockWebServer

    @Before
    fun startServers() {
        server = MockWebServer()
        server.start()
        foreign = MockWebServer()
        foreign.start()
    }

    @After
    fun stopServers() {
        server.shutdown()
        foreign.shutdown()
    }

    private fun png(side: Int = 4): ByteArray {
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.RED)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    private fun pngResponse(side: Int = 4) = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "image/png")
        .setHeader("Cache-Control", "public, max-age=86400")
        .setBody(Buffer().write(png(side)))

    private fun pairing() = Prefs.Pairing(serverUrl = server.url("/").toString(), token = "test-token")

    private fun show(url: String, states: MutableList<AsyncImagePainter.State>) {
        compose.setContent {
            MaterialTheme {
                TrobarImage(
                    url = url,
                    contentDescription = "cover",
                    pairing = pairing(),
                    modifier = Modifier.size(64.dp),
                    onState = { states += it },
                )
            }
        }
    }

    private fun waitUntilSettled(states: List<AsyncImagePainter.State>) {
        compose.waitUntil(timeoutMillis = UI_WAIT_MS) {
            states.lastOrNull().let { it is AsyncImagePainter.State.Success || it is AsyncImagePainter.State.Error }
        }
    }

    @Test
    fun rendersAndSendsTheDeviceCredentialToThePairedServer() {
        server.enqueue(pngResponse())
        val states = mutableListOf<AsyncImagePainter.State>()

        show(server.url("/api/device/artist-image?artist=Aphelion").toString(), states)
        waitUntilSettled(states)

        assert(states.last() is AsyncImagePainter.State.Success) { "expected Success, got ${states.last()}" }
        val request = server.takeRequest()
        assertEquals("Bearer test-token", request.getHeader("Authorization"))
        assertNotNull(request.getHeader("Accept-Language"))
    }

    @Test
    fun aRefusedRequestShowsTheFallbackOnceAndDoesNotRetry() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error": "invalid token"}"""))
        val states = mutableListOf<AsyncImagePainter.State>()

        show(server.url("/api/device/artist-image?artist=Nobody").toString(), states)
        waitUntilSettled(states)

        assert(states.last() is AsyncImagePainter.State.Error) { "expected Error, got ${states.last()}" }
        compose.onNodeWithTag("image_fallback").assertIsDisplayed()
        // Give a retry loop time to show itself before counting.
        Thread.sleep(RETRY_GRACE_MS)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun aForeignHostGetsNoCredential() {
        foreign.enqueue(pngResponse())
        val states = mutableListOf<AsyncImagePainter.State>()

        show(foreign.url("/elsewhere.png").toString(), states)
        waitUntilSettled(states)

        val request = foreign.takeRequest()
        assertNull(request.getHeader("Authorization"))
        assertEquals(0, server.requestCount)
    }

    // A cover seen on Home is shown again on the artist's page in a larger
    // slot. The loader won't reuse the smaller decode for it and loads again;
    // until then the smaller one shows, not the glyph. The disk cache is
    // emptied and the server holds its answer, so the second load stays in
    // flight while the screen is checked.
    @Test
    fun aPictureFirstShownSmallerShowsAtOnceInALargerSlot() {
        server.enqueue(pngResponse(LARGE_PNG))
        server.enqueue(pngResponse(LARGE_PNG).setHeadersDelay(SLOW_ANSWER_MS, TimeUnit.MILLISECONDS))
        val url = server.url("/api/device/library/cover?artist=Aphelion&album=Perihelion").toString()
        val states = mutableListOf<AsyncImagePainter.State>()
        var slot by mutableStateOf(64.dp)
        compose.setContent {
            MaterialTheme {
                key(slot) {
                    TrobarImage(
                        url = url, contentDescription = "cover", pairing = pairing(),
                        modifier = Modifier.size(slot), onState = { states += it },
                    )
                }
            }
        }
        waitUntilSettled(states)
        assert(states.last() is AsyncImagePainter.State.Success) { "expected Success, got ${states.last()}" }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        TrobarImages.loader(context, pairing()).diskCache?.clear()
        states.clear()

        compose.runOnIdle { slot = 180.dp }
        compose.waitUntil(UI_WAIT_MS) { server.requestCount == 2 }

        compose.onNodeWithTag("image_from_memory").assertIsDisplayed()
        compose.onNodeWithTag("image_loading").assertDoesNotExist()
        waitUntilSettled(states)
        val done = states.last()
        assert(done is AsyncImagePainter.State.Success && done.result.dataSource == DataSource.NETWORK) {
            "expected the larger picture from the network, got $done"
        }
    }

    // The control: a picture not in memory shows the glyph while it loads.
    @Test
    fun aPictureNotYetLoadedShowsTheGlyphWhileLoading() {
        server.enqueue(pngResponse(LARGE_PNG).setHeadersDelay(SLOW_ANSWER_MS, TimeUnit.MILLISECONDS))
        val states = mutableListOf<AsyncImagePainter.State>()

        show(server.url("/api/device/library/cover?artist=Aphelion&album=Aphelion").toString(), states)
        compose.waitUntil(UI_WAIT_MS) { server.requestCount == 1 }

        compose.onNodeWithTag("image_loading").assertIsDisplayed()
        compose.onNodeWithTag("image_from_memory").assertDoesNotExist()
        waitUntilSettled(states)
    }

    private companion object {
        const val RETRY_GRACE_MS = 1_000L
        const val LARGE_PNG = 600
        const val SLOW_ANSWER_MS = 3_000L
    }
}
