// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import org.junit.Assert.assertEquals
import org.junit.Test

class ServerNotificationsTest {
    private fun n(key: String, instance: String = "1") =
        ServerNotification(key, instance, "error", "Title $key", "", "/#/admin")

    @Test
    fun eachOccurrenceIsPostedOnce() {
        val list = ServerNotifications(listOf(n("a")), listOf(n("b")))
        val (first, remember) = notificationsToPost(list, emptySet())
        assertEquals(listOf("a", "b"), first.map { it.key })
        val (second, _) = notificationsToPost(list, remember)
        assertEquals(emptyList<ServerNotification>(), second)
    }

    @Test
    fun aProblemThatComesBackIsANewOccurrenceAndIsPostedAgain() {
        val (_, remember) = notificationsToPost(ServerNotifications(listOf(n("a", "1")), emptyList()), emptySet())
        val (again, _) = notificationsToPost(ServerNotifications(listOf(n("a", "2")), emptyList()), remember)
        assertEquals(listOf("a|2"), again.map { it.id })
    }

    @Test
    fun whatTheServerNoLongerListsIsForgotten() {
        val (_, remember) = notificationsToPost(ServerNotifications(listOf(n("a")), emptyList()), setOf("gone|1", "a|1"))
        assertEquals(setOf("a|1"), remember)
    }

    @Test
    fun thePagesAddressIsOnTheServer() {
        assertEquals("https://music.example/#/profile", serverPageUrl("https://music.example/", "/#/profile"))
        assertEquals("http://192.0.2.10:5000/#/admin", serverPageUrl("http://192.0.2.10:5000", "/#/admin"))
    }
}
