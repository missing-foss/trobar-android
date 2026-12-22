// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later

package org.missing_foss.trobar

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Android 17's local-network permission. An app targeting API 37 must hold
 * ACCESS_LOCAL_NETWORK to open a connection to an address on the local
 * network; without it the connection times out. Trobar asks only when the
 * server it talks to is on the local network: a server reached over the
 * internet never needs it.
 */
object LocalNetwork {
    /** The permission, on Android versions that have it. */
    const val PERMISSION = Manifest.permission.ACCESS_LOCAL_NETWORK

    private const val ANDROID_17 = 37
    /** fc00::/7: the first byte's top seven bits. */
    private const val ULA_MASK = 0xfe
    private const val ULA_PREFIX = 0xfc

    /** Whether this Android version has the permission at all. */
    fun applies(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= ANDROID_17

    fun granted(context: Context): Boolean =
        !applies() || ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED

    /**
     * Whether [address] is on the local network: the private IPv4 ranges,
     * link-local, and IPv6 unique-local and link-local. Android's page doesn't
     * list the ranges it treats as local, so this is the standard
     * private-address set. Loopback is not local: on Android 17 it connects
     * without the permission (measured). Carrier-grade NAT (100.64.0.0/10,
     * which some VPNs use) is left out until measured on an Android 17 device.
     */
    fun isLocalAddress(address: InetAddress): Boolean = when (address) {
        is Inet4Address -> address.isSiteLocalAddress || address.isLinkLocalAddress
        is Inet6Address -> address.isLinkLocalAddress ||
            (address.address[0].toInt() and ULA_MASK) == ULA_PREFIX // fc00::/7, unique local
        else -> false
    }

    /** A `.local` name is mDNS, so always on the local network. */
    fun isLocalName(host: String): Boolean = host.trimEnd('.').endsWith(".local", ignoreCase = true)

    /**
     * Whether reaching [host] needs the permission: a `.local` name, or a name
     * that resolves to a local address. Resolving is a network call (DNS on
     * port 53 is exempt from the permission), so call this off the main thread.
     */
    fun hostIsLocal(host: String, resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() }): Boolean {
        if (isLocalName(host)) return true
        val addresses = try { resolve(host) } catch (_: Exception) { return false }
        return addresses.isNotEmpty() && addresses.any(::isLocalAddress)
    }

    /** Whether Trobar must ask before reaching [host] from [context]. */
    fun mustAsk(context: Context, host: String, local: Boolean = hostIsLocal(host)): Boolean =
        applies() && local && !granted(context)
}
