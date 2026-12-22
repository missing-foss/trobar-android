// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

// Internal (not private) so PrefsTest can seed/inspect raw preference state
// (e.g. a legacy plaintext token) to exercise migrateTokenIfNeeded() directly.
internal val Context.dataStore by preferencesDataStore(name = "trobar_prefs")

/** Every write to the preferences, on Dispatchers.IO. DataStore runs a
 * write's transform in the caller's context while it holds the store's write
 * lock: a caller whose dispatcher stopped running would hold that lock, and
 * every later write in the process would wait for ever. */
internal suspend fun Context.editPrefs(transform: suspend (MutablePreferences) -> Unit): Preferences =
    withContext(Dispatchers.IO) { dataStore.edit(transform) }

/** Pairing + sync state — server URL/token from the QR code, the SAF tree
 * the user picked once, and the last sync outcome for the status screen. */
// Thin DataStore facade: one small getter (Flow) + setter per preference, so
// the function count scales with the number of prefs, not with complexity.
@Suppress("TooManyFunctions")
object Prefs {
    private val SERVER_URL = stringPreferencesKey("server_url")
    private val TOKEN = stringPreferencesKey("token")
    private val TREE_URI = stringPreferencesKey("tree_uri")
    private val RECOVERY_PENDING = booleanPreferencesKey("recovery_pending")
    // Older versions stored the last sync preformatted ("dd/MM HH:mm", no
    // year); it's shown as is until the next sync replaces it.
    private val LAST_SYNC_AT_LEGACY = stringPreferencesKey("last_sync_at")
    private val LAST_SYNC_AT_MS = longPreferencesKey("last_sync_at_ms")
    private val LAST_SYNC_ERROR = stringPreferencesKey("last_sync_error")
    private val LAST_SYNC_FAILED = intPreferencesKey("last_sync_failed")
    private val LAST_SYNC_FAILURES = stringPreferencesKey("last_sync_failures")
    // The one-time thank-you card on Home: syncs this install finished with
    // no error, and whether either of the card's buttons was pressed.
    private val SUCCESSFUL_SYNCS = intPreferencesKey("successful_syncs")
    private val THANKS_CARD_DONE = booleanPreferencesKey("thanks_card_done")
    // Whether the app has asked for the notification permission. It asks
    // once, after the folder picker; Settings is the way back after that.
    private val NOTIFICATION_PROMPT_DONE = booleanPreferencesKey("notification_prompt_done")
    private val LOCAL_NETWORK_PAUSED = booleanPreferencesKey("local_network_paused")
    private val NETWORK_MODE = stringPreferencesKey("network_mode")
    private val PLAYLIST_SORT = stringPreferencesKey("playlist_sort")
    private val REQUIRE_CHARGING_AND_IDLE = booleanPreferencesKey("require_charging_and_idle")
    private val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
    private val APP_MODE = stringPreferencesKey("app_mode")
    private val BRAND_THEME = stringPreferencesKey("brand_theme")
    private val MATCH_ICON_TO_THEME = booleanPreferencesKey("match_icon_to_theme")
    private val NOMEDIA = booleanPreferencesKey("nomedia")
    private val MISSING_FILE_BEHAVIOR = stringPreferencesKey("missing_file_behavior")
    private val PENDING_MISSING_TRACKS = stringPreferencesKey("pending_missing_tracks")
    private val MISSING_QUESTION = stringPreferencesKey("missing_question")
    private val PENDING_GONE_TRACKS = stringPreferencesKey("pending_gone_tracks")
    private val PENDING_REPLACED_FILES = stringPreferencesKey("pending_replaced_files")
    private val OFFER_OTHER_FILES = booleanPreferencesKey("offer_other_files")
    private val KEPT_OTHER_FILES = stringSetPreferencesKey("kept_other_files")
    private val PENDING_OTHER_FILES = stringPreferencesKey("pending_other_files")
    // The server's notifications (#737): shown in the app, also posted as
    // Android notifications, and which occurrences were posted already.
    private val SERVER_NOTIFICATIONS_SHOWN = booleanPreferencesKey("server_notifications_shown")
    private val SERVER_NOTIFICATIONS_POSTED = booleanPreferencesKey("server_notifications_posted")
    private val SERVER_NOTIFICATIONS_SENT = stringSetPreferencesKey("server_notifications_sent")
    private val OTHER_FILES_SUMMARY = stringPreferencesKey("other_files_summary")
    // The paired server's App API level, refreshed on every probe of
    // /api/device/info; absent until the first probe after pairing.
    private val APP_API = intPreferencesKey("app_api")
    /** This device's name, as last read from the server: shown when the
     * server can't be reached. Forgotten with the pairing. */
    private val DEVICE_NAME = stringPreferencesKey("device_name")
    // The device the header's selector names (#50): this phone's own choice,
    // kept here and not on the server, whose remembered destinations belong
    // to the account -- a choice made on one phone must not become another's.
    private val HEADER_DEVICE = longPreferencesKey("header_device")
    // "wifi_only" | "wifi_and_mobile" | "any" (any = incl. roaming)
    const val NETWORK_WIFI_ONLY = "wifi_only"
    const val NETWORK_WIFI_AND_MOBILE = "wifi_and_mobile"
    const val NETWORK_ANY = "any"

    // what to do when a sync finds a track it believed was
    // already downloaded missing on disk (deleted directly on the device).
    const val MISSING_ASK = "ask"
    const val MISSING_ALWAYS_RESYNC = "always_resync"
    const val MISSING_ALWAYS_EXCLUDE = "always_exclude"

    data class Pairing(val serverUrl: String, val token: String)

    /** #101: a stored pairing whose token can't be decrypted is a materially
     * different situation from never having paired at all — both used to
     * collapse into a bare `null`, which is exactly why the bug looked like
     * silent data loss with no way to tell the two apart from the outside. */
    sealed class PairingState {
        object NotPaired : PairingState()

        /** The URL is still readable (plaintext, never encrypted) even
         * though the token isn't — kept so re-pairing can offer it back to
         * the user instead of a blank form. */
        data class TokenUnreadable(val serverUrl: String) : PairingState()
        data class Paired(val pairing: Pairing) : PairingState()
    }

    fun pairing(context: Context): Flow<PairingState> =
        context.dataStore.data.map { prefs ->
            val url = prefs[SERVER_URL]
            val stored = prefs[TOKEN]
            if (url == null || stored == null) {
                PairingState.NotPaired
            } else {
                // Token is Keystore-encrypted at rest; decrypt transparently.
                // A legacy plaintext token (no PREFIX) is returned as-is so
                // existing pairings keep working until migrateTokenIfNeeded()
                // upgrades them.
                val token = if (TokenCrypto.isEncrypted(stored)) TokenCrypto.decrypt(stored) else stored
                if (token != null) PairingState.Paired(Pairing(url, token)) else PairingState.TokenUnreadable(url)
            }
        }

    suspend fun setPairing(context: Context, serverUrl: String, token: String) {
        val encrypted = TokenCrypto.encrypt(token)
        context.editPrefs {
            it[SERVER_URL] = serverUrl
            it[TOKEN] = encrypted
            it.remove(APP_API) // a different server until its first probe says otherwise
            it.remove(SERVER_NOTIFICATIONS_SENT) // another server's occurrences
            it.remove(HEADER_DEVICE) // its ids are another server's
            it.remove(DEVICE_NAME) // another enrollment's, until it is read
        }
    }

    /** One-time upgrade for installs paired by an older version: re-store a
     *  legacy plaintext token encrypted, so existing devices gain Keystore
     *  protection without a re-pair. No-op once the token is encrypted. */
    suspend fun migrateTokenIfNeeded(context: Context) {
        // Best-effort: a Keystore hiccup here must never crash startup — if it
        // fails the token just stays plaintext (still functional) until next time.
        try {
            context.editPrefs { prefs ->
                val stored = prefs[TOKEN] ?: return@editPrefs
                if (!TokenCrypto.isEncrypted(stored)) {
                    prefs[TOKEN] = TokenCrypto.encrypt(stored)
                }
            }
        } catch (ignored: Exception) {
            // leave as-is
        }
    }

    suspend fun clearPairing(context: Context) {
        context.editPrefs {
            it.remove(SERVER_URL)
            it.remove(TOKEN)
            it.remove(APP_API)
            it.remove(SERVER_NOTIFICATIONS_SENT)
            it.remove(HEADER_DEVICE)
            it.remove(DEVICE_NAME)
            it.remove(LOCAL_NETWORK_PAUSED)
        }
    }

    /** null: never read from the server since this pairing was stored. */
    fun deviceName(context: Context): Flow<String?> =
        context.dataStore.data.map { it[DEVICE_NAME] }

    suspend fun setDeviceName(context: Context, name: String) {
        context.editPrefs { it[DEVICE_NAME] = name }
    }

    suspend fun clearDeviceName(context: Context) {
        context.editPrefs { it.remove(DEVICE_NAME) }
    }

    /** null: no probe has answered since this pairing was stored. */
    fun appApi(context: Context): Flow<Int?> =
        context.dataStore.data.map { it[APP_API] }

    suspend fun setAppApi(context: Context, level: Int) {
        context.editPrefs { it[APP_API] = level }
    }

    suspend fun clearAppApi(context: Context) {
        context.editPrefs { it.remove(APP_API) }
    }

    /** null: nothing chosen, so the header names this phone. */
    fun headerDevice(context: Context): Flow<Long?> =
        context.dataStore.data.map { it[HEADER_DEVICE] }

    suspend fun setHeaderDevice(context: Context, deviceId: Long) {
        context.editPrefs { it[HEADER_DEVICE] = deviceId }
    }

    suspend fun clearHeaderDevice(context: Context) {
        context.editPrefs { it.remove(HEADER_DEVICE) }
    }

    /** Changing the server address alone (token stays — same device
     * identity, just reachable at a different URL, e.g. LAN IP changed).
     * The App API level is forgotten with it: the new address can be a
     * different machine on an older build, and the next probe re-reads it. */
    suspend fun setServerUrl(context: Context, serverUrl: String) {
        context.editPrefs {
            it[SERVER_URL] = serverUrl
            it.remove(APP_API)
        }
    }

    fun treeUri(context: Context): Flow<String?> =
        context.dataStore.data.map { it[TREE_URI] }

    suspend fun setTreeUri(context: Context, uri: String) {
        context.editPrefs {
            // What was found or kept in another folder says nothing about
            // this one: its paths are relative to the old folder.
            if (it[TREE_URI] != uri) {
                it.remove(KEPT_OTHER_FILES)
                it.remove(PENDING_OTHER_FILES)
                it.remove(OTHER_FILES_SUMMARY)
            }
            it[TREE_URI] = uri
        }
    }

    suspend fun clearTreeUri(context: Context) {
        context.editPrefs { it.remove(TREE_URI) }
    }

    /** #34: set when a device (re-)enrolls; the next sync checks whether the
     * chosen folder already holds a library and, if so, runs the recovery
     * handshake (source_of_truth=device + manifest) before its first pull, so a
     * reinstalled/migrated device is neither wiped nor made to re-download. */
    fun recoveryPending(context: Context): Flow<Boolean> =
        context.dataStore.data.map { it[RECOVERY_PENDING] ?: false }

    suspend fun setRecoveryPending(context: Context, pending: Boolean) {
        context.editPrefs { it[RECOVERY_PENDING] = pending }
    }

    /** When the last sync finished, in the app's language, or null if none
     * has. Stored as epoch millis and formatted here, when it's read. */
    fun lastSyncAt(context: Context): Flow<String?> =
        context.dataStore.data.map { prefs ->
            prefs[LAST_SYNC_AT_MS]?.let { formatSyncTime(it, AppLanguage.locale(context)) } ?: prefs[LAST_SYNC_AT_LEGACY]
        }

    fun formatSyncTime(epochMillis: Long, locale: Locale): String =
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale).format(Date(epochMillis))

    fun lastSyncError(context: Context): Flow<String?> =
        context.dataStore.data.map { it[LAST_SYNC_ERROR] }

    suspend fun recordSyncResult(
        context: Context, atEpochMillis: Long, error: String?, failed: Int = 0, failures: List<SyncFailure> = emptyList(),
    ) {
        context.editPrefs {
            it[LAST_SYNC_AT_MS] = atEpochMillis
            it.remove(LAST_SYNC_AT_LEGACY)
            if (error != null) it[LAST_SYNC_ERROR] = error else it.remove(LAST_SYNC_ERROR)
            it[LAST_SYNC_FAILED] = failed
            if (failures.isEmpty()) it.remove(LAST_SYNC_FAILURES) else it[LAST_SYNC_FAILURES] = failuresJson(failures)
        }
    }

    /** When the last sync ended, for showing how long ago. */
    fun lastSyncAtMillis(context: Context): Flow<Long?> = context.dataStore.data.map { it[LAST_SYNC_AT_MS] }

    /** How many tracks the last sync failed on, all of them. */
    fun lastSyncFailed(context: Context): Flow<Int> = context.dataStore.data.map { it[LAST_SYNC_FAILED] ?: 0 }

    /** The last sync's failures, as far as they were kept. */
    fun lastSyncFailures(context: Context): Flow<List<SyncFailure>> =
        context.dataStore.data.map { parseFailures(it[LAST_SYNC_FAILURES]) }

    private fun failuresJson(failures: List<SyncFailure>) = JSONArray(
        failures.map { JSONObject().put("path", it.path).put("reason", it.reason) },
    ).toString()

    private fun parseFailures(json: String?): List<SyncFailure> {
        if (json == null) return emptyList()
        return try {
            val arr = JSONArray(json)
            List(arr.length()) { arr.getJSONObject(it).let { o -> SyncFailure(o.getString("path"), o.getString("reason")) } }
        } catch (ignored: JSONException) {
            emptyList()
        }
    }

    /** Manual dismiss for the persistent "last error" line — a
     * clean sync already clears it, but a recurring failure would otherwise
     * pin the message to the status screen with no way to acknowledge it. */
    suspend fun clearSyncError(context: Context) {
        context.editPrefs {
            it.remove(LAST_SYNC_ERROR)
            it.remove(LAST_SYNC_FAILURES)
            it.remove(LAST_SYNC_FAILED)
        }
    }

    /** Successful syncs on this install before Home shows the thank-you card. */
    const val THANKS_CARD_SYNCS = 50

    fun successfulSyncs(context: Context): Flow<Int> =
        context.dataStore.data.map { it[SUCCESSFUL_SYNCS] ?: 0 }

    suspend fun countSuccessfulSync(context: Context) {
        context.editPrefs { it[SUCCESSFUL_SYNCS] = (it[SUCCESSFUL_SYNCS] ?: 0) + 1 }
    }

    /** Whether Home shows the thank-you card: from the 50th successful sync
     * on, until either of its buttons is pressed. */
    fun thanksCardShown(context: Context): Flow<Boolean> = context.dataStore.data.map {
        it[THANKS_CARD_DONE] != true && (it[SUCCESSFUL_SYNCS] ?: 0) >= THANKS_CARD_SYNCS
    }

    suspend fun setThanksCardDone(context: Context) {
        context.editPrefs { it[THANKS_CARD_DONE] = true }
    }

    suspend fun notificationPromptDone(context: Context): Boolean =
        context.dataStore.data.first()[NOTIFICATION_PROMPT_DONE] == true

    suspend fun setNotificationPromptDone(context: Context) {
        context.editPrefs { it[NOTIFICATION_PROMPT_DONE] = true }
    }

    /** A background sync stopped for the local-network permission, and
     * nothing has synced since: allowing should start one at once. */
    suspend fun localNetworkPaused(context: Context): Boolean =
        context.dataStore.data.first()[LOCAL_NETWORK_PAUSED] == true

    suspend fun setLocalNetworkPaused(context: Context, paused: Boolean) {
        context.editPrefs { it[LOCAL_NETWORK_PAUSED] = paused }
    }

    /** Both thank-you card keys gone, as on a fresh install: for tests. */
    suspend fun resetThanksCard(context: Context) {
        context.editPrefs {
            it.remove(SUCCESSFUL_SYNCS)
            it.remove(THANKS_CARD_DONE)
        }
    }

    fun networkMode(context: Context): Flow<String> =
        context.dataStore.data.map { it[NETWORK_MODE] ?: NETWORK_WIFI_ONLY }

    suspend fun setNetworkMode(context: Context, mode: String) {
        context.editPrefs { it[NETWORK_MODE] = mode }
    }

    /** The Playlists tab's order, as a PlaylistSort name; null until one is chosen. */
    fun playlistSort(context: Context): Flow<String?> = context.dataStore.data.map { it[PLAYLIST_SORT] }

    suspend fun setPlaylistSort(context: Context, sort: String) {
        context.editPrefs { it[PLAYLIST_SORT] = sort }
    }

    /** #93: opt-in WorkManager constraints on the PERIODIC sync only —
     * SyncWorker.triggerManualSync() deliberately never reads this, since an
     * explicit "sync now" tap means now, not "whenever the phone happens to
     * be idle on the charger". Off by default: requiring both can push the
     * periodic sync well past its usual 6-hour interval, which is the
     * user's opt-in tradeoff to make, not a surprise default. */
    fun requireChargingAndIdle(context: Context): Flow<Boolean> =
        context.dataStore.data.map { it[REQUIRE_CHARGING_AND_IDLE] ?: false }

    suspend fun setRequireChargingAndIdle(context: Context, required: Boolean) {
        context.editPrefs { it[REQUIRE_CHARGING_AND_IDLE] = required }
    }

    fun useDynamicColor(context: Context): Flow<Boolean> =
        context.dataStore.data.map { it[DYNAMIC_COLOR] ?: false }

    suspend fun setUseDynamicColor(context: Context, enabled: Boolean) {
        context.editPrefs { it[DYNAMIC_COLOR] = enabled }
    }

    /** Simple or Full pinned on this device, or Auto (the default); see
     * [resolveAppMode]. */
    fun appModeChoice(context: Context): Flow<String> =
        context.dataStore.data.map { it[APP_MODE] ?: AppModeChoice.AUTO }

    suspend fun setAppModeChoice(context: Context, choice: String) {
        context.editPrefs { it[APP_MODE] = choice }
    }

    /** The brand theme's key (BrandTheme.key); troubadour when never set. */
    fun brandTheme(context: Context): Flow<String> =
        context.dataStore.data.map { it[BRAND_THEME] ?: BrandTheme.DEFAULT.key }

    suspend fun setBrandTheme(context: Context, key: String) {
        context.editPrefs { it[BRAND_THEME] = key }
    }

    /** Whether the launcher icon follows the brand theme (LauncherIcon);
     * off by default, so the icon stays Troubadour's. */
    fun matchIconToTheme(context: Context): Flow<Boolean> =
        context.dataStore.data.map { it[MATCH_ICON_TO_THEME] ?: false }

    suspend fun setMatchIconToTheme(context: Context, enabled: Boolean) {
        context.editPrefs { it[MATCH_ICON_TO_THEME] = enabled }
    }

    // the artist-pictures setting moved to the device (web UI,
    // /api/device/info) — the old local pref is retired; its stored value
    // is simply ignored by this version.

    // Off by default; enabling it shows a warning first since a .nomedia
    // file hides the WHOLE sync folder (audio included) from any app that
    // discovers media via MediaStore, not just galleries.
    fun nomediaEnabled(context: Context): Flow<Boolean> =
        context.dataStore.data.map { it[NOMEDIA] ?: false }

    suspend fun setNomediaEnabled(context: Context, enabled: Boolean) {
        context.editPrefs { it[NOMEDIA] = enabled }
    }

    // "ask" (default), "always_resync", or "always_exclude" — see the
    // MISSING_* constants above.
    fun missingFileBehavior(context: Context): Flow<String> =
        context.dataStore.data.map { it[MISSING_FILE_BEHAVIOR] ?: MISSING_ASK }

    suspend fun setMissingFileBehavior(context: Context, mode: String) {
        context.editPrefs { it[MISSING_FILE_BEHAVIOR] = mode }
    }

    // Raw JSON array of {"track_id":Long,"relative_path":String} — tracks
    // found missing locally during the last sync while behavior was "ask",
    // still awaiting the user's decision. Surfaced in the sync card in Settings; cleared
    // once resolved (or the next sync overwrites it with the current set).
    /** The tracks no longer on the server the last sync found: a JSON list of
     * {track_id, relative_path, copy}, `copy` being whether this phone holds
     * one. Null when there are none. */
    fun pendingGoneTracks(context: Context): Flow<String?> =
        context.dataStore.data.map { it[PENDING_GONE_TRACKS] }

    suspend fun setPendingGoneTracks(context: Context, json: String?) {
        context.editPrefs { if (json != null) it[PENDING_GONE_TRACKS] = json else it.remove(PENDING_GONE_TRACKS) }
    }

    /** Old copies a format change left behind: a JSON list of
     * {relative_path, size}. Null when there are none. */
    fun pendingReplacedFiles(context: Context): Flow<String?> =
        context.dataStore.data.map { it[PENDING_REPLACED_FILES] }

    suspend fun setPendingReplacedFiles(context: Context, json: String?) {
        context.editPrefs { if (json != null) it[PENDING_REPLACED_FILES] = json else it.remove(PENDING_REPLACED_FILES) }
    }

    /** A download landed at [landed]: that path is Trobar's file again, so
     * it leaves the list (a switch back to the old format writes the track
     * where its old copy was). [replaced], the old copy it replaces, joins the
     * list. One edit, read and written together, so downloads running side
     * by side never drop each other's; paths compare without case, as the
     * storage does, and none is listed twice. */
    internal suspend fun recordLanded(context: Context, landed: String, replaced: ReplacedFileInfo?) {
        context.editPrefs {
            val listed = parsePendingReplaced(it[PENDING_REPLACED_FILES])
            var next = listed.filterNot { f -> f.relativePath.equals(landed, ignoreCase = true) }
            if (replaced != null && next.none { f -> f.relativePath.equals(replaced.relativePath, ignoreCase = true) }) {
                next = next + replaced
            }
            if (next != listed) {
                if (next.isEmpty()) it.remove(PENDING_REPLACED_FILES) else it[PENDING_REPLACED_FILES] = replacedJson(next)
            }
        }
    }

    /** Whether the app shows the server's notifications. Off by default. */
    fun serverNotificationsShown(context: Context): Flow<Boolean> =
        context.dataStore.data.map { it[SERVER_NOTIFICATIONS_SHOWN] ?: false }

    /** Whether a sync also posts them as Android notifications: only while
     * they are shown. Off by default. */
    fun serverNotificationsPosted(context: Context): Flow<Boolean> =
        context.dataStore.data.map { it[SERVER_NOTIFICATIONS_SHOWN] == true && it[SERVER_NOTIFICATIONS_POSTED] == true }

    /** Off also turns posting off: the second switch lives inside the first. */
    suspend fun setServerNotificationsShown(context: Context, shown: Boolean) {
        context.editPrefs {
            it[SERVER_NOTIFICATIONS_SHOWN] = shown
            if (!shown) it[SERVER_NOTIFICATIONS_POSTED] = false
        }
    }

    suspend fun setServerNotificationsPosted(context: Context, posted: Boolean) {
        context.editPrefs { it[SERVER_NOTIFICATIONS_POSTED] = posted }
    }

    /** The occurrences ([ServerNotification.id]) already posted. */
    suspend fun serverNotificationsSent(context: Context): Set<String> =
        context.dataStore.data.first()[SERVER_NOTIFICATIONS_SENT] ?: emptySet()

    suspend fun setServerNotificationsSent(context: Context, ids: Set<String>) {
        context.editPrefs { it[SERVER_NOTIFICATIONS_SENT] = ids }
    }

    /** Settings' "Offer them for deletion": off unless the person turns it on. */
    fun offerOtherFiles(context: Context): Flow<Boolean> =
        context.dataStore.data.map { it[OFFER_OTHER_FILES] ?: false }

    /** Off also takes the offer away now, not at the next sync. */
    suspend fun setOfferOtherFiles(context: Context, offer: Boolean) {
        context.editPrefs {
            it[OFFER_OTHER_FILES] = offer
            if (!offer) it.remove(PENDING_OTHER_FILES)
        }
    }

    /** Music Trobar didn't put in the folder, offered for deletion: a JSON
     * list of {relative_path, size}. Null when there is none to offer. */
    fun pendingOtherFiles(context: Context): Flow<String?> =
        context.dataStore.data.map { it[PENDING_OTHER_FILES] }

    suspend fun setPendingOtherFiles(context: Context, json: String?) {
        context.editPrefs { if (json != null) it[PENDING_OTHER_FILES] = json else it.remove(PENDING_OTHER_FILES) }
    }

    /** How many files Trobar didn't put in the folder, and their bytes, as
     * the last sync that could read the folder found them, kept ones too:
     * the note in Settings. Null until a sync has measured it. */
    fun otherFilesSummary(context: Context): Flow<Pair<Int, Long>?> =
        context.dataStore.data.map { p ->
            p[OTHER_FILES_SUMMARY]?.split(',')?.takeIf { it.size == 2 }?.let { (n, b) ->
                n.toIntOrNull()?.let { count -> b.toLongOrNull()?.let { count to it } }
            }
        }

    /** The person kept these: they are never offered again. Paths compare
     * without case, as the storage does. */
    suspend fun keepOtherFiles(context: Context, paths: Collection<String>) {
        if (paths.isEmpty()) return
        val keep = paths.mapTo(HashSet()) { p -> p.lowercase() }
        context.editPrefs {
            it[KEPT_OTHER_FILES] = (it[KEPT_OTHER_FILES] ?: emptySet()) + keep
            val left = parsePendingReplaced(it[PENDING_OTHER_FILES]).filterNot { f -> f.relativePath.lowercase() in keep }
            if (left.isEmpty()) it.remove(PENDING_OTHER_FILES) else it[PENDING_OTHER_FILES] = replacedJson(left)
        }
    }

    /** What a sync found in the folder that Trobar didn't put there. The
     * summary counts all of it; the offer, when it's on, leaves out what the
     * person kept and the old copies already offered on their own. One edit,
     * so a Keep or a switch turned off meanwhile is read, not overwritten. */
    internal suspend fun recordOtherFiles(context: Context, found: List<ReplacedFileInfo>) {
        context.editPrefs {
            it[OTHER_FILES_SUMMARY] = "${found.size},${found.sumOf { f -> f.size }}"
            val kept = it[KEPT_OTHER_FILES] ?: emptySet()
            val oldCopies = parsePendingReplaced(it[PENDING_REPLACED_FILES]).mapTo(HashSet()) { f -> f.relativePath.lowercase() }
            val offer = if (it[OFFER_OTHER_FILES] == true) {
                found.filterNot { f -> f.relativePath.lowercase().let { p -> p in kept || p in oldCopies } }
            } else {
                emptyList()
            }
            if (offer.isEmpty()) it.remove(PENDING_OTHER_FILES) else it[PENDING_OTHER_FILES] = replacedJson(offer)
        }
    }

    /** Delete these files ran: what could not be deleted stays offered, and
     * the note stops counting what was. */
    internal suspend fun otherFilesDeleted(context: Context, deleted: List<ReplacedFileInfo>, left: List<ReplacedFileInfo>) {
        context.editPrefs {
            if (left.isEmpty()) it.remove(PENDING_OTHER_FILES) else it[PENDING_OTHER_FILES] = replacedJson(left)
            it[OTHER_FILES_SUMMARY]?.split(',')?.takeIf { s -> s.size == 2 }?.let { (n, b) ->
                val count = ((n.toIntOrNull() ?: 0) - deleted.size).coerceAtLeast(0)
                val bytes = ((b.toLongOrNull() ?: 0L) - deleted.sumOf { f -> f.size }).coerceAtLeast(0L)
                it[OTHER_FILES_SUMMARY] = "$count,$bytes"
            }
        }
    }

    fun pendingMissingTracks(context: Context): Flow<String?> =
        context.dataStore.data.map { it[PENDING_MISSING_TRACKS] }

    suspend fun setPendingMissingTracks(context: Context, json: String?) {
        context.editPrefs {
            if (json != null) it[PENDING_MISSING_TRACKS] = json else it.remove(PENDING_MISSING_TRACKS)
        }
    }

    /** The question about the tracks deleted from the phone, to open once:
     * [MISSING_FROM_SYNC_NOW] when Sync now stopped to ask it
     * (SyncWorker.askAboutMissing), [MISSING_FROM_NOTIFICATION] when the
     * notification was tapped. The app clears it when it opens it. */
    fun missingQuestion(context: Context): Flow<String?> =
        context.dataStore.data.map { it[MISSING_QUESTION] }

    suspend fun setMissingQuestion(context: Context, from: String?) {
        context.editPrefs { if (from != null) it[MISSING_QUESTION] = from else it.remove(MISSING_QUESTION) }
    }

    const val MISSING_FROM_SYNC_NOW = "sync_now"
    const val MISSING_FROM_NOTIFICATION = "notification"
}
