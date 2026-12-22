// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.net.Uri

/** Destinations. The four tabs and the screens pushed over them; in Simple
 * mode, the Sync screen and the few screens pushed over it. */
object Routes {
    /** Simple mode's one screen. */
    const val SYNC = "sync"
    const val HOME = "home"
    const val LIBRARY = "library"
    const val PLAYLISTS = "playlists"
    const val BASKET = "basket"
    const val SETTINGS = "settings"
    const val ABOUT = "about"
    const val SERVER_NOTIFICATIONS = "server_notifications"
    const val SCROBBLING = "scrobbling"
    const val MISSING_ASK_FROM = "from"
    const val MISSING_ASK = "missing-ask?$MISSING_ASK_FROM={$MISSING_ASK_FROM}"
    fun missingAsk(from: String) = "missing-ask?$MISSING_ASK_FROM=$from"
    const val SELECTIONS_DEVICE = "deviceId"
    const val SELECTIONS = "selections/{$SELECTIONS_DEVICE}"
    fun selections(deviceId: Long) = "selections/$deviceId"
    const val WIDGET_PREFS = "widget-prefs"
    /** The playlist subscriptions, pushed over the Playlists tab; [SUBSCRIPTIONS_URL]
     * carries a link shared from another app into the add field. */
    const val SUBSCRIPTIONS = "playlist-subscriptions?url={url}"
    const val SUBSCRIPTIONS_URL = "url"
    fun subscriptions(url: String? = null): String =
        "playlist-subscriptions" + if (url != null) "?url=" + Uri.encode(url) else ""
    val TABS = listOf(HOME, LIBRARY, PLAYLISTS, SETTINGS)
}
