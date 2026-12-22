// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** What a failed request says on screen, for each kind of failure. */
@RunWith(AndroidJUnit4::class)
class RequestFailureTest {
    private val text: (Int) -> String = { "res:$it" }

    @Test
    fun anAnswerKeepsTheServersOwnText() {
        assertEquals("Code expiré", requestFailureText(ServerErrorException("Code expiré", 400), text))
        assertEquals("Refusé", requestFailureText(UnauthorizedException("Refusé"), text))
    }

    @Test
    fun noAnswerSaysTheServerCouldNotBeReachedNeverWhere() {
        val noAnswer = listOf(
            java.net.ConnectException("failed to connect to /192.0.2.1 (port 5000) from /192.0.2.9 (port 41234) after 15000ms"),
            java.net.UnknownHostException("Unable to resolve host \"music.example\": No address associated with hostname"),
            java.net.SocketTimeoutException("timeout"),
            java.io.IOException("unexpected end of stream on http://192.0.2.1:5000/..."),
            // OkHttp's answer to a stored address it can't build a request from.
            IllegalArgumentException("Expected URL scheme 'http' or 'https' but was 'ftp'"),
        )
        for (e in noAnswer) {
            assertEquals(e.toString(), "res:${R.string.request_unreachable}", requestFailureText(e, text))
        }
    }

    @Test
    fun anAnswerThatDoesNotReadSaysSo() {
        assertEquals("res:${R.string.home_load_unreadable}", requestFailureText(JSONException("Value <html> of type java.lang.String"), text))
    }

    @Test
    fun aScreenCanSayMoreAboutNoAnswer() {
        assertEquals("res:${R.string.app_api_unreachable}",
            requestFailureText(java.net.ConnectException("failed"), text, unreachable = R.string.app_api_unreachable))
        assertEquals("Code expiré",
            requestFailureText(ServerErrorException("Code expiré", 400), text, unreachable = R.string.app_api_unreachable))
    }
}
