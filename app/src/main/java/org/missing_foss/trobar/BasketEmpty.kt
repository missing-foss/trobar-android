// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * The basket with nothing staged: where the device it sends to stands, and,
 * for this phone, Sync now. The device is the one chosen at the top, and the
 * line naming it changes it. For this phone: what the server still has to
 * send, or up to date. Tracks deleted from the phone are asked about by Sync
 * now and by the notification of a sync on its own, not shown here. For another device: what waits for it, and when it
 * was last seen; it syncs on its own, so no Sync now.
 */
@Composable
internal fun EmptyBasket(
    pairing: Prefs.Pairing,
    shared: AppState,
    onSyncNow: () -> Unit,
    modifier: Modifier = Modifier,
    // The basket hides the tabs and the sync indicator with them: it shows the run itself.
    status: SyncStatus = rememberSyncStatus(),
) {
    val sharedState by shared.state.collectAsState()
    val target = sharedState.destination
    val thisPhone = target != null && target.id == sharedState.thisDeviceId
    val notices = rememberNotices()
    // How many copies Keep just kept: said once, until the basket closes or
    // the next sync starts. A kept track can come back to the library and
    // be synced again, and then "never deleted" is no longer true of it.
    var kept by rememberSaveable { mutableIntStateOf(0) }
    var keptOld by rememberSaveable { mutableIntStateOf(0) }
    var keptOther by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(status.phase) {
        if (status.phase == SyncPhase.RUNNING) {
            kept = 0
            keptOld = 0
            keptOther = 0
        }
    }
    // A finished run changes what the server still has to send.
    LaunchedEffect(status.phase) { if (status.phase == SyncPhase.SUCCEEDED) shared.reload() }

    Column(
        modifier.verticalScroll(rememberScrollState()).padding(horizontal = 28.dp, vertical = 16.dp).testTag("empty_basket"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (target != null) TargetLine(sharedState, target, shared::chooseDevice)
        if (target != null) {
            if (thisPhone) {
                KeptLine(R.plurals.gone_tracks_kept, if (notices.gone.isEmpty()) kept else 0, "gone_kept")
                KeptLine(R.plurals.replaced_files_kept, if (notices.replaced.isEmpty()) keptOld else 0, "replaced_kept")
                KeptLine(R.plurals.other_files_kept, if (notices.other.isEmpty()) keptOther else 0, "other_kept")
            }
            TargetState(target, thisPhone, status, notices)
            if (thisPhone) {
                PhoneActions(pairing, status, notices, onSyncNow) { which, n ->
                    when (which) {
                        Kept.GONE -> kept = n
                        Kept.OLD_COPIES -> keptOld = n
                        Kept.OTHER -> keptOther = n
                    }
                }
            } else {
                Explanation(lastSeen(target.lastSeenAt))
            }
        }
        Text(
            stringResource(R.string.basket_empty),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 16.dp),
        )
    }
}

/** Where the chosen device stands. For this phone the notices come first,
 * gone tracks, then old copies, then other music. */
@Composable
private fun TargetState(target: AppDevice, thisPhone: Boolean, status: SyncStatus, notices: Notices) {
    val pending = target.syncStatus.pendingCount
    when {
        thisPhone && notices.gone.isNotEmpty() -> GoneTracksState(status, notices.gone)
        thisPhone && notices.replaced.isNotEmpty() -> ReplacedFilesState(status, notices.replaced)
        thisPhone && notices.other.isNotEmpty() -> OtherFilesState(status, notices.other)
        pending > 0 -> {
            StateMark(Icons.Filled.ArrowDownward)
            if (thisPhone) {
                Headline(pluralStringResource(R.plurals.basket_to_download, pending, pending))
                Explanation(stringResource(R.string.basket_to_download_explain))
            } else {
                Headline(pluralStringResource(R.plurals.basket_waiting, pending, pending))
                Explanation(stringResource(R.string.basket_waiting_explain, target.name))
            }
        }
        else -> {
            StateMark(Icons.Filled.Check)
            Headline(stringResource(R.string.basket_up_to_date))
            Explanation(
                if (thisPhone) stringResource(R.string.basket_up_to_date_this_phone)
                else stringResource(R.string.basket_up_to_date_other, target.name),
            )
        }
    }
}

@Composable
private fun GoneTracksState(status: SyncStatus, gone: List<GoneTrackInfo>) {
    status.result?.takeIf { status.phase == SyncPhase.SUCCEEDED && it.gone > 0 }?.let {
        Text(finishedSummary(it), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("basket_sync_result"))
    }
    StateMark(Icons.Filled.PriorityHigh)
    Headline(pluralStringResource(R.plurals.gone_tracks_notice, gone.size, gone.size))
    Explanation(goneExplanation(gone))
    MissingTracksWhich(gone.map { MissingTrackInfo(it.trackId, it.relativePath) })
}

/** Sync now for this phone, and the run while it lasts. */
@Composable
private fun ThisPhoneActions(status: SyncStatus, onSyncNow: () -> Unit) {
    // Open while a sync waits, as on the status card: it starts the wait again.
    Button(onClick = onSyncNow, enabled = status.phase != SyncPhase.RUNNING, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.sync_now_button))
    }
    if (status.phase == SyncPhase.RUNNING) {
        Text(
            if (status.checking) stringResource(R.string.sync_checking_files)
            else stringResource(R.string.sync_in_progress) +
                if (status.total > 0) " " + stringResource(R.string.sync_progress_count, status.done, status.total) else "",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** "For Pixel 6 ▾": the device the basket sends to, the one chosen at the top. A tap lists the others. */
@Composable
private fun TargetLine(state: SharedState, target: AppDevice, onChoose: (Long) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth().clickable { open = true }.testTag("basket_target"),
        ) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.basket_for), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    target.name + if (target.id == state.thisDeviceId) " · " + stringResource(R.string.basket_this_phone) else "",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f).padding(start = 8.dp),
                )
                Icon(Icons.Filled.ArrowDropDown, contentDescription = stringResource(R.string.basket_change_target))
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            state.devices.forEach { device ->
                DropdownMenuItem(
                    text = { Text(device.name) },
                    leadingIcon = { DeviceIcon(device.icon, device.deviceType, contentDescription = null) },
                    trailingIcon = {
                        if (device.id == target.id) {
                            Icon(Icons.Filled.Check, contentDescription = stringResource(R.string.header_destination_current))
                        }
                    },
                    onClick = { open = false; onChoose(device.id) },
                )
            }
        }
    }
}

@Composable
private fun StateMark(icon: ImageVector) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.padding(top = 24.dp)) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(14.dp).size(28.dp))
    }
}

@Composable
private fun Headline(text: String) {
    Text(text, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
}

@Composable
private fun Explanation(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
}

/** "Last seen 2 hours ago", from the server's UTC timestamp; as it came if it doesn't parse. */
@Composable
private fun lastSeen(at: String?): String {
    val context = LocalContext.current
    if (at == null) return stringResource(R.string.basket_never_seen)
    val millis = remember(at) {
        try {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(at)?.time
        } catch (ignored: java.text.ParseException) {
            null
        }
    }
    val locale = remember(context) { AppLanguage.locale(context) }
    return stringResource(R.string.basket_last_seen, millis?.let { relativeSyncTime(it, System.currentTimeMillis(), locale) } ?: at)
}

/** "Kept: N …", said once after Keep, while [count] is above 0. */
@Composable
private fun KeptLine(plural: Int, count: Int, tag: String) {
    if (count > 0) {
        Text(
            pluralStringResource(plural, count, count),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag(tag),
        )
    }
}

/** The basket's line for the old copies: the result of this sync, then the
 * headline, the space they take and which they are. */
@Composable
private fun ReplacedFilesState(status: SyncStatus, files: List<ReplacedFileInfo>) {
    status.result?.takeIf { status.phase == SyncPhase.SUCCEEDED }?.let {
        Text(finishedSummary(it), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("basket_sync_result"))
    }
    StateMark(Icons.Filled.PriorityHigh)
    Headline(pluralStringResource(R.plurals.replaced_files_notice, files.size, files.size))
    Explanation(replacedExplanation(files))
    ReplacedFilesWhich(files)
}

/** The basket's line for the music Trobar didn't put here, when Settings
 * offers it: the result of this sync, the headline, the space, which. */
@Composable
private fun OtherFilesState(status: SyncStatus, files: List<ReplacedFileInfo>) {
    status.result?.takeIf { status.phase == SyncPhase.SUCCEEDED }?.let {
        Text(finishedSummary(it), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("basket_sync_result"))
    }
    StateMark(Icons.Filled.PriorityHigh)
    Headline(pluralStringResource(R.plurals.other_files_notice, files.size, files.size))
    Explanation(otherExplanation(files))
    ReplacedFilesWhich(files)
}

/** What the last syncs left for the person to decide, as stored. */
private data class Notices(
    val gone: List<GoneTrackInfo>, val replaced: List<ReplacedFileInfo>,
    val other: List<ReplacedFileInfo>,
)

/** Which notice's Keep was pressed, for the line that says so once. */
private enum class Kept { GONE, OLD_COPIES, OTHER }

@Composable
private fun rememberNotices(): Notices {
    val context = LocalContext.current
    val goneJson by remember { Prefs.pendingGoneTracks(context) }.collectAsState(initial = null)
    val replacedJson by remember { Prefs.pendingReplacedFiles(context) }.collectAsState(initial = null)
    val otherJson by remember { Prefs.pendingOtherFiles(context) }.collectAsState(initial = null)
    return remember(goneJson, replacedJson, otherJson) {
        Notices(parsePendingGone(goneJson), parsePendingReplaced(replacedJson),
            parsePendingReplaced(otherJson))
    }
}

/** This phone's buttons: for the tracks no longer on the server first, then
 * the old copies a format change left, then the music Trobar didn't put
 * here, else Sync now. [onKept] says
 * which notice was kept, and how many. */
@Composable
private fun PhoneActions(
    pairing: Prefs.Pairing, status: SyncStatus, notices: Notices, onSyncNow: () -> Unit,
    onKept: (which: Kept, count: Int) -> Unit,
) {
    val idle = status.phase != SyncPhase.RUNNING && status.phase != SyncPhase.WAITING
    when {
        notices.gone.isNotEmpty() -> GoneTracksActions(pairing, notices.gone, enabled = idle, onKept = { onKept(Kept.GONE, it) })
        notices.replaced.isNotEmpty() -> ReplacedFilesActions(notices.replaced, enabled = idle, onKept = { onKept(Kept.OLD_COPIES, it) })
        notices.other.isNotEmpty() -> OtherFilesActions(notices.other, enabled = idle, onKept = { onKept(Kept.OTHER, it) })
        else -> ThisPhoneActions(status, onSyncNow)
    }
}
