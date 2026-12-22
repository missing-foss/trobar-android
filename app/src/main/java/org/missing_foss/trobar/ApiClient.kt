// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** [estimatedSize] is what the server expects the track to take here: a
 * transcoded file's size isn't known until it's written. Null from a
 * server too old to send it. */
/** [replaces]: the file this device already holds the track under, by
 * another name (a format change); once the new file is written, that one is
 * no longer Trobar's, and the person is asked about it. */
/** [album] and [albumArtist]: the album as the library names it, sent for a
 * track already on the device; its folder can't name it (a « : » in a title
 * is a « - » on the device). Null from a server too old to send them. */
data class TrackRef(val trackId: Long, val relativePath: String, val size: Long,
                    val transcode: Boolean = false, val estimatedSize: Long? = null,
                    val replaces: String? = null,
                    val album: String? = null, val albumArtist: String? = null)
data class TrackDeleteRef(val trackId: Long, val relativePath: String)
/** [gone]: tracks this device holds whose files left the server's library.
 * The server never asks to delete them; the person keeps or deletes them
 * here. They are also in [downloaded]. Empty from a server too old to send it. */
data class Changes(val toDownload: List<TrackRef>, val toDelete: List<TrackDeleteRef>, val downloaded: List<TrackRef>,
                   val playlists: List<PlaylistRef> = emptyList(), val gone: List<TrackDeleteRef> = emptyList())
/** a server-generated.m3u8 for one playlist assigned to this device. */
data class PlaylistRef(val name: String, val filename: String, val content: String)

/** #34: the device API returned 401 — the token is no longer valid (e.g. the
 * server was reinstalled). Distinct from a plain network failure so the UI can
 * offer Re-enroll instead of Retry. Subclasses IOException so existing broad
 * catches keep working. */
class UnauthorizedException(message: String) : IOException(message)

/** The server answered, and the answer was an error: not a failure to reach it. */
class ServerErrorException(message: String, val code: Int) : IOException(message)

/** HTTP 416: the bytes asked for to resume a download aren't in the file
 * the server has now (it shrank: re-tagged, re-encoded). Only a fresh
 * download from the start can help. */
class RangeNotSatisfiableException(message: String) : IOException(message)

private const val HTTP_RANGE_NOT_SATISFIABLE = 416
/** `appApi` is the server's App API level (0 when the server predates it,
 * or sends anything but a number for it) -- the capability the Home and
 * Library tabs are gated on. */
data class DeviceInfo(val name: String, val maxSizeBytes: Long?, val deviceType: String,
                      val artistImages: String? = null, val sourceOfTruth: String = "server",
                      val appApi: Int = 0, val icon: String? = null,
                      val transcodeFormat: String? = null)
/** #34 recovery: how many uploaded device paths the server matched against its
 * library (marked downloaded) vs didn't recognize. */
data class ManifestResult(val matched: Int, val unmatched: Int)

/** #239/#81: one row from GET /api/device/fingerprints or one row to push
 * via POST /api/device/provenance — same shape either direction. `path` is
 * the same device_path() wire form as [TrackRef.relativePath];
 * `fingerprint` is always the SOURCE audio's, even on a transcoding device
 * holding an MP3 — don't try to verify it against the local file, it won't
 * match, by design (see the server's provenance.py docstring). */
/** `seq` is the server's fingerprint_seq: strictly increasing as
 * fingerprints are computed, the high-water mark for an incremental walk
 * (null from a server too old to send it). */
data class FingerprintEntry(val trackId: Long, val fingerprint: String, val path: String,
                            val seq: Long? = null)
/** `nextAfter` null means the cursor walk is done; `pending` can still be
 * > 0 on that last page — those tracks just don't have a server-computed
 * fingerprint YET, not an error. */
data class FingerprintPage(val entries: List<FingerprintEntry>, val nextAfter: Long?, val pending: Int)
/** `pending` here is the server's own count of this device's still-
 * unmatched pushed rows — matching happens in a background job, so this
 * response is immediate and doesn't reflect it settling to 0. */
data class ProvenancePushResult(val received: Int, val stored: Int, val pending: Int)

/** Talks to the device-facing API ("/api/device" routes) — Bearer-token
 * auth, no ForwardAuth involved (that router is deliberately excluded from
 * Authentik in docker-compose.yaml on the server, since a native client
 * can't follow an HTML login redirect). */
class ApiClient(context: Context, private val serverUrl: String, private val token: String) {
    private val appContext = context.applicationContext
    // The app's one client (TrobarHttp): timeouts live there now, and the
    // image loader shares its pool.
    private val client = TrobarHttp.client
    // The device API's own answers the screens may show offline (Settings).
    private val answers = OfflineAnswers(appContext, serverUrl, token)

    private fun baseUrl() = serverUrl.trimEnd('/')

    // Only the device-API's 5 error-message strings (main.py's
    // _authenticated_device/api_device_file/api_device_artist_image) depend
    // on this — the server has no cookie/session for this Bearer-token API,
    // so Accept-Language is the only signal it has for which language to
    // reply in. Reflects the same locale the app's own UI is currently
    // showing (explicit override, or the system locale under "System").
    private fun currentLanguageTag(): String = appLanguageTag(appContext)

    private fun authed(url: String): Request.Builder =
        Request.Builder().url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept-Language", currentLanguageTag())

    /** The server now returns {"error": "..."} on device-API failures
     * (see device_api_error_json in main.py) — surface that text directly
     * (e.g. in a Snackbar) instead of a bare "info HTTP 401". */
    private fun requireSuccess(resp: Response, action: String) = requireSuccess(appContext, resp, action)

    /** This device's own registered identity (name + configured storage
     * limit), as set in the web UI's Profil > Appareils list — the app
     * never stores this itself, only the server URL + token from pairing. */
    fun getDeviceInfo(): DeviceInfo {
        val url = "${baseUrl()}/api/device/info"
        val key = url + "\n" + currentLanguageTag()
        // As AppApiHttp.get: a copy is served only inside an OfflineReads
        // context, and only when the server could not be reached at all; a
        // refused token or a server error says so as it always did.
        val resp = try {
            client.newCall(authed(url).build()).execute()
        } catch (e: IOException) {
            val reads = OfflineReads.current()
            val saved = reads?.let { answers.read(key) } ?: throw e
            reads.served(saved.readAt)
            return parseDeviceInfo(saved.body)
        }
        val body = resp.use {
            requireSuccess(it, "info")
            it.body?.string() ?: "{}"
        }
        answers.write(key, body, System.currentTimeMillis())
        return parseDeviceInfo(body)
    }

    private fun parseDeviceInfo(body: String): DeviceInfo {
        val json = JSONObject(body)
        val max = if (json.isNull("max_size_bytes")) null else json.optLong("max_size_bytes")
        val artistImages = if (json.isNull("artist_images")) null else json.optString("artist_images")
        return DeviceInfo(json.optString("name", "?"), max, json.optString("device_type", "phone"),
                          artistImages, json.optString("source_of_truth", "server"),
                          appApi = (json.opt("app_api") as? Number)?.toInt() ?: 0,
                          icon = if (json.isNull("icon")) null else json.optString("icon"),
                          transcodeFormat = if (json.isNull("transcode_format")) null else json.optString("transcode_format"))
    }

    /** #63: 'device' stops the server pruning this device's tracks (survives a
     * server DB loss); 'server' is the default conform-to-server behavior. */
    fun setSourceOfTruth(value: String) {
        val json = JSONObject().put("source_of_truth", value)
        val body = json.toString().toRequestBody("application/json".toMediaType())
        val req = authed("${baseUrl()}/api/device/source-of-truth").method("PATCH", body).build()
        client.newCall(req).execute().use { resp -> requireSuccess(resp, "source-of-truth") }
    }

    /** This device's own artist images: null (off), "small" or "full". A
     * server older than the route answers 404 (ServerErrorException.code). */
    fun setArtistImages(value: String?) {
        val json = JSONObject().put("artist_images", value ?: JSONObject.NULL)
        val body = json.toString().toRequestBody("application/json".toMediaType())
        val req = authed("${baseUrl()}/api/device/artist-images").method("PATCH", body).build()
        client.newCall(req).execute().use { resp -> requireSuccess(resp, "artist-images") }
    }

    /** #34 recovery: tell a freshly re-enrolled device's server which tracks
     * this device already holds — the server-relative device paths from
     * getChanges' wire form (Artiste/Album/NN - Titre.ext) — so they're marked
     * 'downloaded' instead of re-fetched. Must be paired with
     * setSourceOfTruth("device") set FIRST (or the next server recompute prunes
     * the tracks it just marked) — see SyncEngine's recovery step. */
    fun postManifest(paths: List<String>): ManifestResult {
        val json = JSONObject().put("paths", JSONArray(paths))
        val body = json.toString().toRequestBody("application/json".toMediaType())
        val req = authed("${baseUrl()}/api/device/manifest").post(body).build()
        client.newCall(req).execute().use { resp ->
            requireSuccess(resp, "manifest")
            val obj = JSONObject(resp.body?.string() ?: "{}")
            return ManifestResult(obj.optInt("matched"), obj.optInt("unmatched"))
        }
    }

    /** The playlists a person made in the sync folder (see
     * collectDevicePlaylists), the whole set found this sync; the server
     * makes each one a playlist of the device's owner and removes one
     * missing from a later upload. Returns the count the server recorded,
     * or null when the server predates this (404), so a newer app on an
     * older server just carries on. */
    fun postDevicePlaylists(playlists: List<DevicePlaylist>): Int? {
        val items = JSONArray()
        for (pl in playlists) items.put(JSONObject().put("path", pl.path).put("entries", JSONArray(pl.entries)))
        val body = JSONObject().put("playlists", items).toString().toRequestBody("application/json".toMediaType())
        val req = authed("${baseUrl()}/api/device/playlists").post(body).build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == HTTP_NOT_FOUND) return null
            requireSuccess(resp, "playlists")
            return JSONObject(resp.body?.string() ?: "{}").optInt("playlists")
        }
    }

    /** Reports this device's actual free + total space (see
     * StorageUtils.kt) so the web UI can flag a configured limit that
     * doesn't physically fit, and show overall device storage usage.
     *
     * `foreignBytes` is the music in the sync folder that Trobar did not
     * put there, and it is OMITTED FROM THE BODY when null rather than
     * sent as 0. The server treats an absent field as "this client did not
     * measure it" and leaves whatever it had; a zero would be a
     * measurement claiming the folder holds nothing but ours. Every caller
     * that cannot measure -- an older build, a revoked tree permission, a
     * scan that threw -- must reach this with null and not with a
     * default. */
    fun reportStorage(freeBytes: Long, totalBytes: Long, foreignBytes: Long? = null, reserveBytes: Long? = null) {
        val json = JSONObject().put("free_bytes", freeBytes).put("total_bytes", totalBytes)
        if (foreignBytes != null) json.put("foreign_bytes", foreignBytes)
        if (reserveBytes != null) json.put("reserve_bytes", reserveBytes)
        val body = json.toString().toRequestBody("application/json".toMediaType())
        val req = authed("${baseUrl()}/api/device/storage").post(body).build()
        client.newCall(req).execute().use { resp -> requireSuccess(resp, "storage") }
    }

    /** Plays of music other apps played, by their metadata (App API
     * level 8, PlaysWire's limits). The server keeps them only if the
     * owner keeps a play history, ignores one it already has, and forwards
     * them to the services the owner chose. Returns how many it stored. */
    fun postPlays(plays: List<OtherAppPlay>): Int {
        val items = JSONArray()
        for (p in plays) items.put(PlaysWire.toJson(p))
        val body = JSONObject().put("plays", items).toString().toRequestBody("application/json".toMediaType())
        val req = authed("${baseUrl()}/api/device/plays").post(body).build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == HTTP_BAD_REQUEST) refusedPlays(resp)?.let { throw PlaysRefusedException(it) }
            requireSuccess(resp, "plays")
            // A 200 that isn't the server's reply (a captive portal's page,
            // say) means the plays never arrived: fail, so they stay queued.
            val reply = try {
                JSONObject(resp.body?.string().orEmpty())
            } catch (e: JSONException) {
                throw IOException("plays: not the server's reply", e)
            }
            if (!reply.has("enabled")) throw IOException("plays: not the server's reply")
            return reply.optInt("stored")
        }
    }

    /** One sync finished with no error: the server only counts it, for the
     * thank-you card administrators see in the web UI. A server older than
     * this call answers 404, which the caller ignores. */
    fun reportSyncCompleted() {
        val body = "{}".toRequestBody("application/json".toMediaType())
        val req = authed("${baseUrl()}/api/device/sync-completed").post(body).build()
        client.newCall(req).execute().use { resp -> requireSuccess(resp, "sync-completed") }
    }

    /** Lets the device set its own allocation from the Settings screen —
     * mirrors what the web UI's Profil > Appareils can already do, but
     * through the Bearer-token device API instead of an Authentik session. */
    fun updateLimit(maxSizeBytes: Long?) {
        val json = JSONObject().put("max_size_bytes", maxSizeBytes ?: JSONObject.NULL)
        val body = json.toString().toRequestBody("application/json".toMediaType())
        val req = authed("${baseUrl()}/api/device/limit").method("PATCH", body).build()
        client.newCall(req).execute().use { resp -> requireSuccess(resp, "limit") }
    }

    fun getChanges(): Changes {
        val req = authed("${baseUrl()}/api/device/changes").build()
        client.newCall(req).execute().use { resp ->
            requireSuccess(resp, "changes")
            val body = JSONObject(resp.body?.string() ?: "{}")
            val playlists = mutableListOf<PlaylistRef>()
            body.optJSONArray("playlists")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    playlists.add(PlaylistRef(o.getString("name"), o.getString("filename"), o.getString("content")))
                }
            }
            return Changes(
                toDownload = parseTrackRefs(body.optJSONArray("to_download")),
                toDelete = parseDeleteRefs(body.optJSONArray("to_delete")),
                downloaded = parseTrackRefs(body.optJSONArray("downloaded")),
                playlists = playlists,
                gone = parseDeleteRefs(body.optJSONArray("gone")),
            )
        }
    }

    /** #239/#81: one page of this device's server-computed fingerprints,
     * cursor-paginated on ascending track_id — walk with `after =
     * page.nextAfter` until it's null (see [syncProvenanceFingerprints]).
     * `limit` is clamped to [FINGERPRINT_PAGE_MAX] server-side regardless
     * of what's asked for here. */
    fun getFingerprintsPage(
        after: Long,
        limit: Int = FINGERPRINT_PAGE_DEFAULT,
        computedAfter: Long? = null,
    ): FingerprintPage {
        val since = computedAfter?.let { "&computed_after=$it" } ?: ""
        val url = "${baseUrl()}/api/device/fingerprints?after=$after&limit=$limit$since"
        client.newCall(authed(url).build()).execute().use { resp ->
            requireSuccess(resp, "fingerprints")
            val body = JSONObject(resp.body?.string() ?: "{}")
            val entries = mutableListOf<FingerprintEntry>()
            body.optJSONArray("entries")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val seq = if (o.has("fingerprint_seq") && !o.isNull("fingerprint_seq")) o.getLong("fingerprint_seq") else null
                    entries.add(FingerprintEntry(o.getLong("track_id"), o.getString("fingerprint"), o.getString("path"), seq))
                }
            }
            val nextAfter = if (body.isNull("next_after")) null else body.optLong("next_after")
            return FingerprintPage(entries, nextAfter, body.optInt("pending"))
        }
    }

    /** #239 PR2/#85: push this device's locally-held provenance back to
     * the server for recovery matching. At most [PROVENANCE_PUSH_MAX]
     * entries per call — more is a 400, not a truncation (server-
     * enforced, all-or-nothing per page); paging is the caller's job (see
     * [pushPendingProvenance]), this just sends what it's given. */
    fun pushProvenance(entries: List<FingerprintEntry>): ProvenancePushResult {
        val arr = JSONArray()
        for (e in entries) {
            arr.put(JSONObject().put("track_id", e.trackId).put("fingerprint", e.fingerprint).put("path", e.path))
        }
        val json = JSONObject().put("entries", arr)
        val body = json.toString().toRequestBody("application/json".toMediaType())
        val req = authed("${baseUrl()}/api/device/provenance").post(body).build()
        client.newCall(req).execute().use { resp ->
            requireSuccess(resp, "provenance")
            val obj = JSONObject(resp.body?.string() ?: "{}")
            return ProvenancePushResult(obj.optInt("received"), obj.optInt("stored"), obj.optInt("pending"))
        }
    }

    /** Reports the user's (or a standing preference's) decision
     * about tracks the server believed were already downloaded but were
     * found missing on disk: `redownload` flips them back to pending,
     * `exclude` stops them being silently re-queued without touching
     * whatever selection still nominally requires them. */
    fun resolveMissingTracks(redownload: List<Long>, exclude: List<Long>) {
        val json = JSONObject()
            .put("redownload", JSONArray(redownload))
            .put("exclude", JSONArray(exclude))
        val body = json.toString().toRequestBody("application/json".toMediaType())
        val req = authed("${baseUrl()}/api/device/missing-tracks").post(body).build()
        client.newCall(req).execute().use { resp -> requireSuccess(resp, "missing-tracks") }
    }

    /** Keep these tracks no longer on the server as this device's own files:
     * the server forgets them, so they are never synced or deleted again. */
    fun keepGone(trackIds: List<Long>) {
        val body = JSONObject().put("keep", JSONArray(trackIds)).toString().toRequestBody("application/json".toMediaType())
        val req = authed("${baseUrl()}/api/device/gone").post(body).build()
        client.newCall(req).execute().use { resp -> requireSuccess(resp, "gone") }
    }

    private fun parseTrackRefs(arr: JSONArray?): List<TrackRef> {
        val out = mutableListOf<TrackRef>()
        if (arr == null) return out
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(TrackRef(o.getLong("track_id"), o.getString("relative_path"), o.getLong("size"),
                             o.optBoolean("transcode", false),
                             if (o.has("estimated_size")) o.getLong("estimated_size") else null,
                             if (o.isNull("replaces")) null else o.getString("replaces"),
                             o.stringOrNull("album"), o.stringOrNull("album_artist")))
        }
        return out
    }

    private fun parseDeleteRefs(arr: JSONArray?): List<TrackDeleteRef> {
        val out = mutableListOf<TrackDeleteRef>()
        if (arr == null) return out
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(TrackDeleteRef(o.getLong("track_id"), o.getString("relative_path")))
        }
        return out
    }

    /** Streams a track's bytes. Caller is responsible for closing the
     * returned response (use `.use {}`). */
    fun downloadFile(trackId: Long, resumeFromByte: Long = 0): Response {
        val builder = authed("${baseUrl()}/api/device/file/$trackId")
        if (resumeFromByte > 0) builder.header("Range", "bytes=$resumeFromByte-")
        val resp = client.newCall(builder.build()).execute()
        if (!resp.isSuccessful) {
            val message = responseErrorMessage(resp, appContext.getString(R.string.api_error_file, trackId, resp.code))
            resp.close()
            if (resp.code == HTTP_RANGE_NOT_SATISFIABLE) throw RangeNotSatisfiableException(message)
            // With its code: a 404 is a track no longer on the server, not a failure.
            throw ServerErrorException(message, resp.code)
        }
        return resp
    }

    /** bytesOnDevice = what actually landed on the device — for a plain
     * copy that's the original size, for a transcoded track the MP3's
     * (the server-tracked "size" on a to_download entry is always the
     * original's, so it can't be reused here). Left null falls back
     * server-side to tracks.size in the usage math. */
    fun ack(trackId: Long, status: String, bytesOnDevice: Long? = null) {
        val json = JSONObject().put("track_id", trackId).put("status", status)
        if (bytesOnDevice != null) json.put("bytes_on_device", bytesOnDevice)
        val body = json.toString().toRequestBody("application/json".toMediaType())
        val req = authed("${baseUrl()}/api/device/ack").post(body).build()
        client.newCall(req).execute().use { resp -> requireSuccess(resp, "ack") }
    }

    /** Bytes of an artist's picture (for the artist.jpg-in-folder feature),
     * or null if Roon has none for this artist — a 404 here is a normal,
     * expected outcome (most artists won't resolve), not a sync failure. */
    fun downloadArtistImage(artist: String, small: Boolean = false): ByteArray? {
        val url = "${baseUrl()}/api/device/artist-image?artist=" +
            java.net.URLEncoder.encode(artist, "UTF-8") +
            if (small) "&size=small" else ""
        client.newCall(authed(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) return null
            return resp.body?.bytes()
        }
    }

    companion object {
        private const val FINGERPRINT_PAGE_DEFAULT = 200
        // #239/#85: matches the server's own _PROVENANCE_PUSH_MAX
        // (main.py) — sending more than this in one POST is a 400, not a
        // truncation, so pushPendingProvenance pages at exactly this cap.
        const val PROVENANCE_PUSH_MAX = 500
    }
}

/** The app UI's current language (explicit choice, else the system locale)
 * as a bare language tag — the only locale signal the token-less device API
 * has, since it carries no cookie/session. Shared by [ApiClient.authed] and the
 * pre-pairing [redeemEnrollment] below. */
internal fun appLanguageTag(context: Context): String = AppLanguage.tag(context)

/** #34/#162: the outcome of redeeming an enrollment code — the server created
 * a device for us and handed back its Bearer token. */
data class EnrollmentResult(val id: Long, val name: String, val token: String)

/** #34/#162: redeem an enrollment code (scanned from a QR or typed by hand)
 * against a server the app is not yet paired with. No auth header — the
 * single-use code IS the credential. The server creates a device with these
 * settings and returns its Bearer token, which the caller then stores and uses
 * for every subsequent device-API call. Throws [IOException] carrying the
 * server's localized message on 400 (invalid/expired/already-used code — get a
 * fresh one) or 429 (rate-limited — back off). */
fun redeemEnrollment(
    context: Context,
    serverUrl: String,
    code: String,
    name: String,
    deviceType: String,
    maxSizeBytes: Long?,
    transcodeFormat: String?,
): EnrollmentResult {
    val payload = JSONObject()
        .put("code", code)
        .put("name", name)
        .put("device_type", deviceType)
        .put("max_size_bytes", maxSizeBytes ?: JSONObject.NULL)
        .put("transcode_format", transcodeFormat ?: JSONObject.NULL)
    val body = payload.toString().toRequestBody("application/json".toMediaType())
    val client = OkHttpClient.Builder()
        .connectTimeout(ENROLL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(ENROLL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()
    val req = Request.Builder()
        .url(serverUrl.trimEnd('/') + "/api/enrollment/redeem")
        .header("Accept-Language", appLanguageTag(context))
        .post(body)
        .build()
    client.newCall(req).execute().use { resp ->
        val text = resp.body?.string()
        if (!resp.isSuccessful) {
            val serverMsg = try {
                text?.let { JSONObject(it).optString("error") }?.takeIf { it.isNotBlank() }
            } catch (ignored: Exception) { null }
            // An answer: the screen shows the server's own text (requestFailureText).
            throw ServerErrorException(
                serverMsg ?: context.getString(R.string.api_error_generic, "enroll", resp.code), resp.code,
            )
        }
        val obj = JSONObject(text ?: "{}")
        return EnrollmentResult(obj.getLong("id"), obj.optString("name", name), obj.getString("token"))
    }
}

private const val ENROLL_TIMEOUT_SECONDS = 30L


private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_BAD_REQUEST = 400

/** The server refused these plays: a 400 carrying its own JSON error. A 400
 * from anything in between (a captive portal, a proxy) is not this: those
 * plays never reached the server, so they must not be dropped. */
class PlaysRefusedException(message: String) : IOException(message)

/** The server's error message when a reply is its own JSON error, else null. */
private fun refusedPlays(resp: Response): String? = try {
    resp.peekBody(Long.MAX_VALUE).string().let { JSONObject(it).optString("error") }.takeIf { it.isNotBlank() }
} catch (ignored: JSONException) {
    null
}
internal const val HTTP_NOT_FOUND = 404

/** The server returns {"error": "..."} on API failures (device_api_error_json
 * in main.py) -- surface that text directly (e.g. in a Snackbar) instead of
 * a bare "info HTTP 401". Shared by the device-API and App API clients. */
internal fun responseErrorMessage(resp: Response, default: String): String {
    val parsed = try {
        resp.body?.string()?.let { JSONObject(it).optString("error") }
    } catch (ignored: Exception) { null }
    return parsed?.takeIf { it.isNotBlank() } ?: default
}

/** #34: a 401 means the token was rejected (e.g. the server was reinstalled
 * clean and no longer knows this device) -- distinct from a network error so
 * the UI can offer Re-enroll rather than Retry. Everything else unsuccessful
 * is an IOException carrying the server's own message. */
internal fun requireSuccess(context: Context, resp: Response, action: String) {
    val default = context.getString(R.string.api_error_generic, action, resp.code)
    if (resp.code == HTTP_UNAUTHORIZED) throw UnauthorizedException(responseErrorMessage(resp, default))
    if (!resp.isSuccessful) throw ServerErrorException(responseErrorMessage(resp, default), resp.code)
}
