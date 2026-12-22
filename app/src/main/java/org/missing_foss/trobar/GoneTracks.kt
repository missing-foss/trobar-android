// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

internal fun parsePendingGone(json: String?): List<GoneTrackInfo> {
    if (json == null) return emptyList()
    return try {
        val arr = JSONArray(json)
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            GoneTrackInfo(o.getLong("track_id"), o.getString("relative_path"), o.optBoolean("copy", true))
        }
    } catch (ignored: Exception) {
        emptyList()
    }
}

/** Keep on this device: the server forgets the copies this phone holds, so
 * they become its own files, never synced or deleted again; the ones it has
 * no copy of are forgotten too. Returns how many copies were kept. Leaves
 * the stored list to the caller: clearing it takes the notice, and the
 * scope running this, away. */
internal suspend fun keepGoneTracks(context: Context, pairing: Prefs.Pairing, gone: List<GoneTrackInfo>): Int {
    val held = gone.filter { it.copy }
    withContext(Dispatchers.IO) {
        val api = ApiClient(context, pairing.serverUrl, pairing.token)
        if (held.isNotEmpty()) api.keepGone(held.map { it.trackId })
        forgetOnServer(api, gone)
    }
    return held.size
}

/** Delete from this device: each copy is deleted here and the server told,
 * as for any removal; the ones with no copy are forgotten. A copy that
 * can't be deleted keeps its track in the notice for another try. */
internal suspend fun deleteGoneTracks(context: Context, pairing: Prefs.Pairing, gone: List<GoneTrackInfo>) {
    val treeUri = Prefs.treeUri(context).firstOrNull()
    val left = mutableListOf<GoneTrackInfo>()
    withContext(Dispatchers.IO) {
        val api = ApiClient(context, pairing.serverUrl, pairing.token)
        val root = treeUri?.let { SyncEngine.rootFor(context, Uri.parse(it)) }
        // Checked once, up front: on a folder whose permission was taken back,
        // a lookup finds nothing rather than failing, which would read as
        // "already gone" and ack a file that is still here.
        val readable = root?.canRead() == true
        val (toAck, stillHere) = deleteHeldCopies(readable, gone.filter { it.copy }) { path ->
            try {
                root?.let { SyncEngine.findLocalFile(it, path) }?.delete()
            } catch (ignored: Exception) {
                false
            }
        }
        left.addAll(stillHere)
        for (track in toAck) api.ack(track.trackId, "removed")
        forgetOnServer(api, gone)
        if (treeUri != null && toAck.isNotEmpty()) {
            val nomedia = Prefs.nomediaEnabled(context).firstOrNull() ?: false
            try {
                MediaIndex.afterSync(context, Uri.parse(treeUri), toAck.map { it.relativePath }, nomedia)
            } catch (ignored: Exception) { /* best-effort */ }
        }
    }
    Prefs.setPendingGoneTracks(context, if (left.isEmpty()) null else goneJson(left))
}

/** Delete's work on this phone's copies, apart from the folder it runs on:
 * [deleteCopy] deletes one by its path and answers true (deleted), false
 * (still there) or null (not there: already gone). Returns the tracks to
 * tell the server about, and those that stay for another try. A folder that
 * can't be read deletes nothing and tells nothing: its lookups can't tell
 * "not there" from "not allowed". */
internal fun deleteHeldCopies(
    readable: Boolean, held: List<GoneTrackInfo>, deleteCopy: (String) -> Boolean?,
): Pair<List<GoneTrackInfo>, List<GoneTrackInfo>> {
    if (!readable) return emptyList<GoneTrackInfo>() to held
    val (stillHere, toAck) = held.partition { deleteCopy(it.relativePath) == false }
    return toAck to stillHere
}

/** Forget them: the tracks this phone has no copy of. */
internal suspend fun forgetGoneTracks(context: Context, pairing: Prefs.Pairing, gone: List<GoneTrackInfo>) {
    withContext(Dispatchers.IO) { forgetOnServer(ApiClient(context, pairing.serverUrl, pairing.token), gone) }
    Prefs.setPendingGoneTracks(context, null)
}

/** The server forgets the tracks with no copy here: excluding a track no
 * longer on the server is how it lets one go. */
private fun forgetOnServer(api: ApiClient, gone: List<GoneTrackInfo>) {
    val noCopy = gone.filter { !it.copy }.map { it.trackId }
    if (noCopy.isNotEmpty()) api.resolveMissingTracks(redownload = emptyList(), exclude = noCopy)
}

private fun goneJson(gone: List<GoneTrackInfo>): String = JSONArray().apply {
    gone.forEach {
        put(org.json.JSONObject().put("track_id", it.trackId).put("relative_path", it.relativePath).put("copy", it.copy))
    }
}.toString()

/** The explanation under the notice's headline: copies here, or none. */
@Composable
internal fun goneExplanation(gone: List<GoneTrackInfo>): String = stringResource(
    if (gone.any { it.copy }) R.string.gone_tracks_explain else R.string.gone_tracks_explain_no_copy,
)

/** The choice for tracks no longer on the server: Keep on this device and
 * Delete from this device (which asks first), or Forget them when this
 * phone has no copy of any. [onKept] gets how many copies were kept. */
@Composable
internal fun GoneTracksActions(
    pairing: Prefs.Pairing, gone: List<GoneTrackInfo>, enabled: Boolean, onKept: (Int) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    val held = gone.count { it.copy }
    fun act(block: suspend () -> Unit) {
        working = true
        scope.launch {
            try {
                block()
            } catch (ignored: Exception) {
                // The notice stays, and so do the buttons: nothing was lost.
            }
            working = false
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        if (held > 0) {
            Button(
                enabled = enabled && !working,
                onClick = {
                    act {
                        // Said before the list goes: its going ends this scope.
                        onKept(keepGoneTracks(context, pairing, gone))
                        Prefs.setPendingGoneTracks(context, null)
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("gone_keep"),
            ) { Text(stringResource(R.string.gone_tracks_keep)) }
            OutlinedButton(
                enabled = enabled && !working,
                onClick = { confirming = true },
                modifier = Modifier.fillMaxWidth().testTag("gone_delete"),
            ) { Text(stringResource(R.string.gone_tracks_delete)) }
        } else {
            Button(
                enabled = enabled && !working,
                onClick = { act { forgetGoneTracks(context, pairing, gone) } },
                modifier = Modifier.fillMaxWidth().testTag("gone_forget"),
            ) { Text(stringResource(R.string.gone_tracks_forget)) }
        }
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(pluralStringResource(R.plurals.gone_tracks_delete_title, held, held)) },
            text = { Text(stringResource(R.string.gone_tracks_delete_body)) },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.cancel_button)) } },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirming = false
                        act { deleteGoneTracks(context, pairing, gone) }
                    },
                    modifier = Modifier.testTag("gone_delete_confirm"),
                ) { Text(stringResource(R.string.gone_tracks_delete_confirm)) }
            },
        )
    }
}

/** The notice in Settings' sync card, in both layouts: how many, why, Show
 * which, and the choice. Nothing when there are none. */
@Composable
internal fun GoneTracksNotice(pairing: Prefs.Pairing, enabled: Boolean) {
    val context = LocalContext.current
    val json by remember { Prefs.pendingGoneTracks(context) }.collectAsState(initial = null)
    val gone = remember(json) { parsePendingGone(json) }
    if (gone.isEmpty()) return
    HorizontalDivider()
    Text(
        pluralStringResource(R.plurals.gone_tracks_notice, gone.size, gone.size),
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.testTag("gone_notice"),
    )
    Text(goneExplanation(gone), style = MaterialTheme.typography.bodySmall)
    MissingTracksWhich(gone.map { MissingTrackInfo(it.trackId, it.relativePath) })
    GoneTracksActions(pairing, gone, enabled)
}
