// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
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
import kotlinx.coroutines.launch

// Music in the sync folder that Trobar didn't put there. Settings says it is
// there, whatever the person chooses; with "Offer them for deletion" on, the
// basket (or, in the simple layout, the sync card) lists it after a sync to
// delete or keep. Kept files are never listed again. Nothing here deletes a
// file the person didn't choose to delete.

/** Delete these files: each is deleted; one that can't be stays offered. */
internal suspend fun deleteOtherFiles(context: Context, files: List<ReplacedFileInfo>) {
    val (deleted, left) = deleteFolderFiles(context, files)
    Prefs.otherFilesDeleted(context, deleted, left)
}

/** In the storage card, under the folder: the folder isn't only Trobar's,
 * and the switch that offers those files for deletion. The note shows
 * whatever the switch says: it is the fact, the switch what the person does
 * about it. The switch shows once a sync has measured the folder. */
@Composable
internal fun OtherFilesSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val summary by remember { Prefs.otherFilesSummary(context) }.collectAsState(initial = null)
    val offer by remember { Prefs.offerOtherFiles(context) }.collectAsState(initial = false)
    val (count, bytes) = summary ?: return
    if (count > 0) {
        Text(
            pluralStringResource(R.plurals.other_files_note, count, count, Formatter.formatShortFileSize(context, bytes)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp).testTag("other_files_note"),
        )
    }
    SwitchRow(
        icon = Icons.Filled.DeleteSweep,
        label = stringResource(R.string.other_files_offer_label),
        description = stringResource(R.string.other_files_offer_description),
        checked = offer,
        onCheckedChange = { on -> scope.launch { Prefs.setOfferOtherFiles(context, on) } },
        modifier = Modifier.testTag("other_files_switch"),
    )
}

/** The explanation under the headline, with the space the files take. */
@Composable
internal fun otherExplanation(files: List<ReplacedFileInfo>): String {
    val context = LocalContext.current
    return stringResource(R.string.other_files_explain, Formatter.formatShortFileSize(context, files.sumOf { it.size }))
}

/** Delete these files, which asks first, or Keep them, never listed again.
 * [onKept] gets how many. */
@Composable
internal fun OtherFilesActions(files: List<ReplacedFileInfo>, enabled: Boolean, onKept: (Int) -> Unit = {}) {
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
            modifier = Modifier.fillMaxWidth().testTag("other_delete"),
        ) { Text(stringResource(R.string.other_files_delete)) }
        OutlinedButton(
            enabled = enabled && !working,
            onClick = {
                act {
                    onKept(files.size)
                    Prefs.keepOtherFiles(context, files.map { it.relativePath })
                }
            },
            modifier = Modifier.fillMaxWidth().testTag("other_keep"),
        ) { Text(stringResource(R.string.other_files_keep)) }
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(pluralStringResource(R.plurals.other_files_delete_title, files.size, files.size)) },
            text = { Text(stringResource(R.string.other_files_delete_body)) },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.cancel_button)) } },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirming = false
                        act { deleteOtherFiles(context, files) }
                    },
                    modifier = Modifier.testTag("other_delete_confirm"),
                ) { Text(stringResource(R.string.gone_tracks_delete_confirm)) }
            },
        )
    }
}

/** The notice in Settings' sync card, where the layout has no basket. */
@Composable
internal fun OtherFilesNotice(enabled: Boolean) {
    val context = LocalContext.current
    val json by remember { Prefs.pendingOtherFiles(context) }.collectAsState(initial = null)
    val files = remember(json) { parsePendingReplaced(json) }
    if (files.isEmpty()) return
    HorizontalDivider()
    Text(
        pluralStringResource(R.plurals.other_files_notice, files.size, files.size),
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.testTag("other_notice"),
    )
    Text(otherExplanation(files), style = MaterialTheme.typography.bodySmall)
    ReplacedFilesWhich(files)
    OtherFilesActions(files, enabled)
}
