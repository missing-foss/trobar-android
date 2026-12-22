// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.content.Context
import android.net.Uri
import android.text.format.Formatter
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
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal fun parsePendingReplaced(json: String?): List<ReplacedFileInfo> {
    if (json == null) return emptyList()
    return try {
        val arr = JSONArray(json)
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            ReplacedFileInfo(o.getString("relative_path"), o.optLong("size", 0L))
        }
    } catch (ignored: Exception) {
        emptyList()
    }
}

internal fun replacedJson(files: List<ReplacedFileInfo>): String = JSONArray().apply {
    files.forEach { put(JSONObject().put("relative_path", it.relativePath).put("size", it.size)) }
}.toString()

/** A download landed at [newPath]: it leaves the list of old copies, and
 * [oldPath], the file it replaces, joins it if it's still in the folder.
 * Never deleted here. Not when the two names differ only by case: on the
 * card's storage that is the file just written. */
internal suspend fun recordLanded(context: Context, root: DocumentFile, newPath: String, oldPath: String?) {
    val old = oldPath?.takeUnless { it.equals(newPath, ignoreCase = true) }?.let { path ->
        try {
            SyncEngine.findLocalFile(root, path)
        } catch (ignored: Exception) {
            null
        }?.let { ReplacedFileInfo(path, it.length()) }
    }
    Prefs.recordLanded(context, newPath, old)
}

/** Delete the old files: each is deleted here; one that can't be stays in
 * the notice for another try. The server already counts none of them. */
internal suspend fun deleteReplacedFiles(context: Context, files: List<ReplacedFileInfo>) {
    val (_, left) = deleteFolderFiles(context, files)
    Prefs.setPendingReplacedFiles(context, if (left.isEmpty()) null else replacedJson(left))
}

/** Deletes each of [files] from the sync folder. Returns those deleted and
 * those that could not be, which a notice keeps for another try; one no
 * longer there is neither. */
internal suspend fun deleteFolderFiles(
    context: Context, files: List<ReplacedFileInfo>,
): Pair<List<ReplacedFileInfo>, List<ReplacedFileInfo>> {
    val treeUri = Prefs.treeUri(context).firstOrNull()
    val left = mutableListOf<ReplacedFileInfo>()
    val deleted = mutableListOf<ReplacedFileInfo>()
    withContext(Dispatchers.IO) {
        val root = treeUri?.let { SyncEngine.rootFor(context, Uri.parse(it)) }
        // As for gone tracks: a folder whose permission was taken back finds
        // nothing, which must not read as "already deleted".
        if (root?.canRead() != true) {
            left.addAll(files)
            return@withContext
        }
        for (file in files) {
            val found = try {
                SyncEngine.findLocalFile(root, file.relativePath)
            } catch (ignored: Exception) {
                null
            }
            when {
                found == null -> Unit
                runCatching { found.delete() }.getOrDefault(false) -> deleted.add(file)
                else -> left.add(file)
            }
        }
        if (deleted.isNotEmpty()) {
            val nomedia = Prefs.nomediaEnabled(context).firstOrNull() ?: false
            try {
                MediaIndex.afterSync(context, Uri.parse(treeUri), deleted.map { it.relativePath }, nomedia)
            } catch (ignored: Exception) { /* best-effort */ }
        }
    }
    return deleted to left
}

/** Keep the old files: they become the person's own, so they are never
 * offered among the files Trobar didn't put here either. */
internal suspend fun keepReplacedFiles(context: Context, files: List<ReplacedFileInfo>) {
    Prefs.keepOtherFiles(context, files.map { it.relativePath })
    Prefs.setPendingReplacedFiles(context, null)
}

/** The explanation under the headline, with the space the old files take. */
@Composable
internal fun replacedExplanation(files: List<ReplacedFileInfo>): String {
    val context = LocalContext.current
    return stringResource(R.string.replaced_files_explain, Formatter.formatShortFileSize(context, files.sumOf { it.size }))
}

/** Keep the old files (they become the person's own, never touched again)
 * or Delete the old files, which asks first. [onKept] gets how many. */
@Composable
internal fun ReplacedFilesActions(files: List<ReplacedFileInfo>, enabled: Boolean, onKept: (Int) -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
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
        Button(
            enabled = enabled && !working,
            onClick = { confirming = true },
            modifier = Modifier.fillMaxWidth().testTag("replaced_delete"),
        ) { Text(stringResource(R.string.replaced_files_delete)) }
        OutlinedButton(
            enabled = enabled && !working,
            onClick = {
                act {
                    onKept(files.size)
                    keepReplacedFiles(context, files)
                }
            },
            modifier = Modifier.fillMaxWidth().testTag("replaced_keep"),
        ) { Text(stringResource(R.string.replaced_files_keep)) }
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(pluralStringResource(R.plurals.replaced_files_delete_title, files.size, files.size)) },
            text = { Text(stringResource(R.string.replaced_files_delete_body)) },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.cancel_button)) } },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirming = false
                        act { deleteReplacedFiles(context, files) }
                    },
                    modifier = Modifier.testTag("replaced_delete_confirm"),
                ) { Text(stringResource(R.string.gone_tracks_delete_confirm)) }
            },
        )
    }
}

/** The notice in Settings' sync card, where the layout has no basket. */
@Composable
internal fun ReplacedFilesNotice(enabled: Boolean) {
    val context = LocalContext.current
    val json by remember { Prefs.pendingReplacedFiles(context) }.collectAsState(initial = null)
    val files = remember(json) { parsePendingReplaced(json) }
    if (files.isEmpty()) return
    HorizontalDivider()
    Text(
        pluralStringResource(R.plurals.replaced_files_notice, files.size, files.size),
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.testTag("replaced_notice"),
    )
    Text(replacedExplanation(files), style = MaterialTheme.typography.bodySmall)
    ReplacedFilesWhich(files)
    ReplacedFilesActions(files, enabled)
}

@Composable
internal fun ReplacedFilesWhich(files: List<ReplacedFileInfo>) =
    MissingTracksWhich(files.mapIndexed { i, f -> MissingTrackInfo(i.toLong(), f.relativePath) })
