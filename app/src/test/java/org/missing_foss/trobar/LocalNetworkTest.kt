// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later

package org.missing_foss.trobar

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class LocalNetworkTest {
    private fun ip(s: String) = InetAddress.getByName(s) // literals: no DNS

    @Test
    fun privateIpv4RangesAreLocal() {
        for (a in listOf("10.0.0.5", "172.16.3.4", "172.31.255.1", "192.168.1.20", "169.254.1.1")) {
            assertTrue(a, LocalNetwork.isLocalAddress(ip(a)))
        }
    }

    @Test
    fun publicIpv4IsNotLocal() {
        // Just outside each private range, and an ordinary public address.
        for (a in listOf("172.15.255.255", "172.32.0.1", "192.169.0.1", "11.0.0.1", "8.8.8.8", "100.64.0.1")) {
            assertFalse(a, LocalNetwork.isLocalAddress(ip(a)))
        }
    }

    @Test
    fun ipv6UniqueLocalAndLinkLocalAreLocal() {
        assertTrue(LocalNetwork.isLocalAddress(ip("fd12:3456::1")))
        assertTrue(LocalNetwork.isLocalAddress(ip("fc00::1")))
        assertTrue(LocalNetwork.isLocalAddress(ip("fe80::1")))
        assertFalse(LocalNetwork.isLocalAddress(ip("2001:db8::1")))
        assertFalse(LocalNetwork.isLocalAddress(ip("fe00::1")))
    }

    @Test
    fun loopbackIsNotLocal() {
        // Measured on Android 17: loopback connects without the permission.
        assertFalse(LocalNetwork.isLocalAddress(ip("127.0.0.1")))
        assertFalse(LocalNetwork.isLocalAddress(ip("127.8.9.10")))
        assertFalse(LocalNetwork.isLocalAddress(ip("::1")))
        assertFalse(LocalNetwork.hostIsLocal("localhost") { listOf(ip("127.0.0.1"), ip("::1")) })
    }

    @Test
    fun dotLocalNamesAreLocalWithoutResolving() {
        var resolved = false
        assertTrue(LocalNetwork.hostIsLocal("music.local") { resolved = true; emptyList() })
        assertTrue(LocalNetwork.hostIsLocal("Music.LOCAL.") { resolved = true; emptyList() })
        assertFalse("a .local name must not need DNS", resolved)
    }

    @Test
    fun aNameIsLocalWhenAnyAddressIs() {
        assertTrue(LocalNetwork.hostIsLocal("nas.example") { listOf(ip("8.8.8.8"), ip("192.168.1.20")) })
        assertFalse(LocalNetwork.hostIsLocal("music.example") { listOf(ip("8.8.8.8")) })
    }

    @Test
    fun anUnresolvableNameIsNotTreatedAsLocal() {
        // Asking for a permission the connection may not need is worse than
        // the connection's own error, which says the server can't be found.
        assertFalse(LocalNetwork.hostIsLocal("nowhere.example") { throw java.net.UnknownHostException(it) })
        assertFalse(LocalNetwork.hostIsLocal("empty.example") { emptyList() })
    }

    @Test
    fun onlyAndroid17AndLaterHaveThePermission() {
        assertFalse(LocalNetwork.applies(36))
        assertTrue(LocalNetwork.applies(37))
    }
}
