// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** When the opt-in says nothing would reach a service. Made-up answers. */
class NothingSentTest {
    private fun service(name: String, on: Boolean) = PlayService(name, on = on, ready = true, error = null)

    @Test
    fun aServerThatDoesNotSayGetsNoNotice() {
        assertNull(nothingWouldBeSent(null))
    }

    @Test
    fun keepOffComesFirstEvenWithAServiceOn() {
        assertEquals(NothingSent.KEEP_OFF, nothingWouldBeSent(WherePlaysGo(keep = false, services = listOf(service("listenbrainz", true)))))
    }

    @Test
    fun keepOffWinsOverNoServiceOn() {
        // Turning a service on would still send nothing: say the first step.
        assertEquals(NothingSent.KEEP_OFF, nothingWouldBeSent(WherePlaysGo(keep = false, services = listOf(service("listenbrainz", false)))))
    }

    @Test
    fun noServiceOnIsSaid() {
        assertEquals(
            NothingSent.NO_SERVICE,
            nothingWouldBeSent(WherePlaysGo(keep = true, services = listOf(service("maloja", false), service("listenbrainz", false)))),
        )
        assertEquals(NothingSent.NO_SERVICE, nothingWouldBeSent(WherePlaysGo(keep = true, services = emptyList())))
    }

    @Test
    fun anOffServiceThatIsNotReadyStillCountsAsOff() {
        val notReady = PlayService("maloja", on = false, ready = false, error = null)
        assertEquals(NothingSent.NO_SERVICE, nothingWouldBeSent(WherePlaysGo(keep = true, services = listOf(notReady))))
    }

    @Test
    fun oneServiceOnIsEnough() {
        assertNull(nothingWouldBeSent(WherePlaysGo(keep = true, services = listOf(service("maloja", false), service("listenbrainz", true)))))
    }
}
