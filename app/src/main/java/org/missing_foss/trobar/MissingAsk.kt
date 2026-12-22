// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The tracks deleted from the phone that sit in one folder of the sync:
 * an album, as the question shows it. [title] and [artist] are the album as
 * the server's library names it; with an older server, the folder's name and
 * the folder above, when there is one. */
internal data class MissingAlbum(val folder: String, val title: String, val artist: String?, val trackIds: List<Long>)

/** The one name every entry gives, or null when one gives none (an older
 * server, a track without an album) or two differ. */
private fun sharedName(names: List<String?>): String? =
    names.distinct().singleOrNull()?.takeIf { it.isNotBlank() }

/** What the person chose for an album; [NONE] until they choose. */
internal enum class MissingChoice { NONE, AGAIN, REMOVE }

/** [tracks] by the folder they were in, ordered by artist and title. A
 * file at the top of the sync folder is its own entry, under its name. A
 * folder takes the library's album and album artist when all its tracks name
 * the same one; otherwise its own name, and the folder above for the artist. */
internal fun missingAlbums(tracks: List<MissingTrackInfo>): List<MissingAlbum> =
    tracks.groupBy { it.relativePath.substringBeforeLast('/', missingDelimiterValue = it.relativePath) }
        .map { (folder, inIt) ->
            val parts = folder.split('/')
            MissingAlbum(
                folder,
                sharedName(inIt.map { it.album }) ?: parts.last(),
                sharedName(inIt.map { it.albumArtist }) ?: parts.getOrNull(parts.size - 2),
                inIt.map { it.trackId },
            )
        }
        .sortedWith(
            compareBy(String.CASE_INSENSITIVE_ORDER, { a: MissingAlbum -> a.artist.orEmpty() })
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title },
        )

/** The server is told what to do with each album's tracks: set back to
 * pending, or no longer expected on this device. The stored list goes, so
 * the next sync starts clean. */
internal suspend fun answerMissing(context: Context, pairing: Prefs.Pairing, albums: List<MissingAlbum>, choices: Map<String, MissingChoice>) {
    fun idsOf(choice: MissingChoice) = albums.filter { choices[it.folder] == choice }.flatMap { it.trackIds }
    withContext(Dispatchers.IO) {
        ApiClient(context, pairing.serverUrl, pairing.token)
            .resolveMissingTracks(redownload = idsOf(MissingChoice.AGAIN), exclude = idsOf(MissingChoice.REMOVE))
    }
    Prefs.setPendingMissingTracks(context, null)
    SyncWorker.cancelMissingNotice(context)
}

/** The question, pushed over the screen it was opened from. */
internal fun NavGraphBuilder.missingAskRoute(pairing: Prefs.Pairing, nav: NavHostController) {
    composable(
        Routes.MISSING_ASK,
        arguments = listOf(navArgument(Routes.MISSING_ASK_FROM) { type = NavType.StringType; defaultValue = Prefs.MISSING_FROM_SYNC_NOW }),
    ) { entry ->
        val fromNotification = entry.arguments?.getString(Routes.MISSING_ASK_FROM) == Prefs.MISSING_FROM_NOTIFICATION
        MissingAskScreen(pairing = pairing, fromNotification = fromNotification, onDone = { nav.popBackStack() })
    }
}

/** Opens the question once Sync now has stopped to ask it, or the
 * notification was tapped ([Prefs.missingQuestion]); not before [ready],
 * the first entry on the stack, as for a shared link. */
@Composable
internal fun TakeMissingQuestion(nav: NavHostController, ready: Boolean) {
    val context = LocalContext.current
    val from by remember { Prefs.missingQuestion(context) }.collectAsState(initial = null)
    LaunchedEffect(from, ready) {
        val asked = from
        if (asked != null && ready) {
            nav.navigate(Routes.missingAsk(asked)) { launchSingleTop = true }
            Prefs.setMissingQuestion(context, null)
        }
    }
}

/** Tracks deleted from the phone: asks, album by album, whether to download
 * them again or remove them from this phone's sync. From Sync now, Sync
 * tells the server and starts the sync; Not now, or back, syncs everything
 * else and leaves those files as they are. From the notification of a
 * background sync ([fromNotification]), Apply and sync does the same as
 * Sync, and back leaves them waiting for an answer. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MissingAskScreen(pairing: Prefs.Pairing, fromNotification: Boolean, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val manualSync = LocalManualSync.current
    // Null until the stored list is read.
    val tracks by remember { Prefs.pendingMissingTracks(context).map { parsePendingMissing(it) } }.collectAsState(initial = null)
    val albums = remember(tracks) { tracks?.let(::missingAlbums) }
    var choices by rememberSaveable { mutableStateOf(HashMap<String, MissingChoice>()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    // Answered elsewhere meanwhile: the list it showed is gone, so it goes too.
    var hadAlbums by remember { mutableStateOf(false) }
    LaunchedEffect(albums) {
        if (!albums.isNullOrEmpty()) hadAlbums = true
        else if (albums != null && hadAlbums && !busy) onDone()
    }

    fun notNow() {
        if (busy) return
        // From the notification, the sync it waits on is the answer, not this.
        if (fromNotification) return onDone()
        // Nothing asked: nothing to leave alone, so no sync either.
        if (albums.isNullOrEmpty()) return onDone()
        busy = true
        scope.launch {
            manualSync.startLeavingMissing(context)
            onDone()
        }
    }
    fun sync(albums: List<MissingAlbum>) {
        busy = true
        error = null
        scope.launch {
            try {
                answerMissing(context, pairing, albums, choices)
                manualSync.start(context)
                onDone()
            } catch (e: Exception) {
                error = requestFailure("answering about the deleted tracks", e, context::getString)
                busy = false
            }
        }
    }

    BackHandler { notNow() }
    Scaffold(
        topBar = {
            TopAppBar(
                colors = trobarTopAppBarColors(),
                title = { Text(stringResource(R.string.missing_ask_title)) },
                navigationIcon = {
                    IconButton(onClick = ::notNow) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back_content_description))
                    }
                },
            )
        },
    ) { padding ->
        val shown = albums.orEmpty()
        val total = shown.sumOf { it.trackIds.size }
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (shown.isEmpty()) return@Column
            Text(pluralStringResource(R.plurals.missing_ask_intro, total, total))
            Text(
                stringResource(if (fromNotification) R.string.missing_ask_waiting else R.string.missing_ask_not_now_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MissingAskList(shown, choices) { folders, choice ->
                choices = HashMap(choices).apply { folders.forEach { put(it, choice) } }
            }
            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("missing_ask_error"))
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                if (!fromNotification) {
                    TextButton(onClick = ::notNow, enabled = !busy, modifier = Modifier.testTag("missing_ask_not_now")) {
                        Text(stringResource(R.string.missing_ask_not_now))
                    }
                }
                Button(
                    onClick = { sync(shown) },
                    enabled = !busy && shown.all { (choices[it.folder] ?: MissingChoice.NONE) != MissingChoice.NONE },
                    modifier = Modifier.testTag("missing_ask_sync"),
                ) {
                    Text(stringResource(if (fromNotification) R.string.missing_ask_apply else R.string.missing_ask_sync))
                }
            }
        }
    }
}

@Composable
private fun MissingAskList(albums: List<MissingAlbum>, choices: Map<String, MissingChoice>, onChoice: (List<String>, MissingChoice) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // With one album, a row for every album would only repeat it.
        if (albums.size > 1) {
            val all = albums.map { choices[it.folder] ?: MissingChoice.NONE }.distinct().singleOrNull() ?: MissingChoice.NONE
            Text(stringResource(R.string.missing_ask_all), style = MaterialTheme.typography.titleSmall)
            TwoChoices(all, "missing_ask_all") { onChoice(albums.map { it.folder }, it) }
            HorizontalDivider()
        }
        albums.forEachIndexed { i, album ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(album.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                val n = album.trackIds.size
                Text(
                    album.artist?.let { pluralStringResource(R.plurals.missing_ask_album_line, n, it, n) }
                        ?: pluralStringResource(R.plurals.missing_ask_tracks, n, n),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TwoChoices(choices[album.folder] ?: MissingChoice.NONE, "missing_ask_album_$i") { onChoice(listOf(album.folder), it) }
            }
        }
        if (albums.any { choices[it.folder] == MissingChoice.REMOVE }) {
            Text(
                stringResource(R.string.missing_ask_remove_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TwoChoices(choice: MissingChoice, tag: String, onChoice: (MissingChoice) -> Unit) {
    val options = listOf(MissingChoice.AGAIN to R.string.missing_ask_again, MissingChoice.REMOVE to R.string.missing_ask_remove)
    val labels = options.map { stringResource(it.second) }
    val style = MaterialTheme.typography.labelLarge
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Side by side, each label has half the row; a word wider than that
        // would be split mid-word (« Retéléch-arger » on the narrowest phone
        // at the largest text size), so the two then stack, full width.
        val half = maxWidth / 2 - SEGMENT_PADDING
        val longestWord = with(LocalDensity.current) {
            labels.flatMap { it.split(' ') }.maxOf { measurer.measure(it, style).size.width }.toDp()
        }
        if (longestWord <= half) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                options.forEachIndexed { i, (c, _) ->
                    SegmentedButton(
                        selected = choice == c,
                        onClick = { onChoice(c) },
                        shape = SegmentedButtonDefaults.itemShape(index = i, count = 2),
                        icon = {},
                        // Wraps between words rather than cut: « Retirer de la
                        // synchro » is longer than half a narrow phone.
                        label = { Text(labels[i], textAlign = TextAlign.Center) },
                        modifier = Modifier.testTag("${tag}_${c.name.lowercase()}"),
                    )
                }
            }
        } else {
            Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEachIndexed { i, (c, _) ->
                    val selected = choice == c
                    OutlinedButton(
                        onClick = { onChoice(c) },
                        colors = if (selected) ButtonDefaults.outlinedButtonColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ) else ButtonDefaults.outlinedButtonColors(),
                        modifier = Modifier.fillMaxWidth()
                            .semantics { this.selected = selected; role = Role.RadioButton }
                            .testTag("${tag}_${c.name.lowercase()}"),
                    ) {
                        Text(labels[i], textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

/** What a segmented button keeps around its label, with room to spare. */
private val SEGMENT_PADDING = 40.dp
