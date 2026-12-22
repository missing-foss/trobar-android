// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** Each time Android has a default network for the app again, and once at
 * the start when it has one. Nothing if the callback can't be registered. */
internal fun networkAvailable(context: Context): Flow<Unit> = callbackFlow {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            trySend(Unit)
        }
    }
    try {
        connectivity.registerDefaultNetworkCallback(callback)
    } catch (e: RuntimeException) {
        // Android's limit on callbacks per app: the probe still runs on the
        // other occasions.
        Log.w(PROBE_TAG, "no network callback", e)
        close()
        return@callbackFlow
    }
    awaitClose { connectivity.unregisterNetworkCallback(callback) }
}
