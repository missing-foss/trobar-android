// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
// The notifications routes of the App API against a local HTTP server
// standing in for trobar-server: the list's shape, the zone and language
// sent, and a dismissal's body. Made-up notifications only.

package org.missing_foss.trobar

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppApiNotificationsClientTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var server: MockWebServer
    private lateinit var api: AppApiNotificationsClient

    @Before
    fun startServer() {
        server = MockWebServer()
        server.start()
        api = AppApiNotificationsClient(context, server.url("/").toString(), "test-token")
    }

    @After
    fun stopServer() {
        server.shutdown()
    }

    private val body = """{
        "mine": [{"key": "tidal_invite:4", "instance": "4", "severity": "info", "since": null,
                  "title": "bob shares a Tidal playlist with you", "detail": "“Road Mix”: accept or decline it on your Profile.",
                  "url": "/#/profile"}],
        "server": [{"key": "job:12", "instance": "12", "severity": "error", "since": "2026-12-05 08:00:00",
                    "title": "A background task failed", "detail": "", "url": "/#/status"}]
    }"""

    @Test
    fun theListComesInItsTwoGroupsWithWordsAndPages() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(body))
        val got = api.notifications("Europe/Zurich")
        assertEquals(
            ServerNotification("tidal_invite:4", "4", "info", "bob shares a Tidal playlist with you",
                "“Road Mix”: accept or decline it on your Profile.", "/#/profile"),
            got.mine.single(),
        )
        assertEquals(listOf("job:12|12"), got.server.map { it.id })
        assertEquals("", got.server.single().detail)
    }

    @Test
    fun itSendsThePhonesZoneTheTokenAndTheAppsLanguage() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"mine": [], "server": []}"""))
        assertEquals(ServerNotifications.NONE, api.notifications("Europe/Zurich"))
        val req = server.takeRequest()
        assertEquals("/api/app/notifications?tz=Europe%2FZurich", req.path)
        assertEquals("Bearer test-token", req.getHeader("Authorization"))
        assertEquals(appLanguageTag(context), req.getHeader("Accept-Language"))
    }

    @Test
    fun aDismissalNamesTheOccurrence() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(body))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok": true}"""))
        val n = api.notifications("UTC").server.single()
        server.takeRequest()
        api.dismiss(n)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/api/app/notifications/dismiss", req.path)
        val sent = JSONObject(req.body.readUtf8())
        assertEquals("job:12", sent.getString("key"))
        assertEquals("12", sent.getString("instance"))
    }

    @Test
    fun aServerWithoutTheRouteIsAnError() {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error": "Not found"}"""))
        assertTrue(runCatching { api.notifications("UTC") }.isFailure)
    }
}
