// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later

package org.missing_foss.trobar

import android.content.Context
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A background sync that stopped for Android 17's local-network permission
 * (SyncWorker): once the permission is granted, the sync it skipped runs at
 * once, rather than with the next periodic run, hours later. Granted from the
 * banner, from the dialog the notification's tap opens, or in Android's
 * settings: the activity checks on each resume.
 */
internal object LocalNetworkPause {
    /** The notification's tap: open the app on the banner and ask. */
    const val EXTRA_ASK = "org.missing_foss.trobar.ASK_LOCAL_NETWORK"

    // The banner's grant and the activity's resume both land here, one after
    // the other: one sync, not a second that replaces the first.
    private val lock = Mutex()

    /** Starts the sync; tests count the calls instead. */
    internal var startSync: suspend (Context) -> Unit = SyncWorker::triggerManualSync

    /** Clears the pause and its notice, and starts the sync. */
    suspend fun afterGrant(context: Context) = lock.withLock { start(context) }

    /** [afterGrant] if a sync is paused and the permission is held now.
     * Whether it did. */
    suspend fun resumeIfAllowed(context: Context, granted: (Context) -> Boolean = LocalNetwork::granted): Boolean =
        lock.withLock {
            if (!Prefs.localNetworkPaused(context) || !granted(context)) return@withLock false
            start(context)
            true
        }

    private suspend fun start(context: Context) {
        Prefs.setLocalNetworkPaused(context, false)
        SyncWorker.cancelLocalNetworkNotice(context)
        startSync(context)
    }
}

/** The notification's tap, from the activity to the shell: [pending] until
 * the shell has put the screen with the banner in front. */
class LocalNetworkAskIn(val pending: Boolean, val onTaken: () -> Unit)
