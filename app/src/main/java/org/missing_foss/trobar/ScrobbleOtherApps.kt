// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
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
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat

/** Android's page for Trobar's notification access, or the list of every
 * app's when the phone has no per-app page. */
internal fun openListenerSettings(context: Context) {
    val me = ComponentName(context, ScrobbleListenerService::class.java).flattenToString()
    val detail = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, me)
    } else {
        null
    }
    val list = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
    for (intent in listOfNotNull(detail, list)) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (ignored: ActivityNotFoundException) { /* try the next */ }
    }
}

/** Re-runs with each ON_RESUME: access is given or taken back in Android's
 * settings, outside the app. Returns how many times it has resumed. */
@Composable
private fun resumeCount(): Int {
    var resumed by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) resumed++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return resumed
}

/** The Settings row's value: off until access is given and an app is on. */
@Composable
fun scrobbleTileValue(): String {
    val context = LocalContext.current
    val resumed = resumeCount()
    val granted = remember(resumed) { ScrobbleListenerService.allowed(context) }
    val on by ScrobbleSettings.appsOn(context).collectAsState(initial = emptySet())
    return if (!granted || on.isEmpty()) {
        stringResource(R.string.scrobble_tile_off)
    } else {
        pluralStringResource(R.plurals.scrobble_tile_on, on.size, on.size)
    }
}

private val SERVICE_NAMES = mapOf("listenbrainz" to "ListenBrainz", "maloja" to "Maloja", "lastfm" to "Last.fm")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScrobbleOtherAppsScreen(
    pairing: Prefs.Pairing,
    onBack: () -> Unit,
    // The known scrobblers installed; a test gives its own list.
    installedScrobblers: List<String>? = null,
    // Whether Android recorded the install as from a file; a test says.
    fromFile: Boolean? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Access, the queue and the server's answer are read again each time
    // the screen comes back.
    val resumed = resumeCount()
    var granted by remember { mutableStateOf(ScrobbleListenerService.allowed(context)) }
    var waiting by remember { mutableIntStateOf(0) }
    LaunchedEffect(resumed) {
        granted = ScrobbleListenerService.allowed(context)
        waiting = withContext(Dispatchers.IO) { OtherAppPlayQueue.of(context).size() }
    }
    val level by Prefs.appApi(context).collectAsState(initial = null)
    val plays = remember(pairing) { PlaysSwitcher(context, pairing) }
    LaunchedEffect(level, resumed) {
        // Adding the observer replays ON_RESUME at once: wait for it, so
        // opening the screen asks the server once, not twice.
        if (resumed == 0) return@LaunchedEffect
        if ((level ?: 0) >= APP_API_WHERE_PLAYS_GO) plays.read()
    }
    val where = plays.where
    val canSwitch = (level ?: 0) >= APP_API_SWITCH_PLAYS
    val switch = { keep: Boolean?, service: Pair<String, Boolean>? -> plays.switch(scope, keep, service) }
    val appsOn by ScrobbleSettings.appsOn(context).collectAsState(initial = emptySet())
    val musicOnly by ScrobbleSettings.musicOnly(context).collectAsState(initial = true)
    val percent by ScrobbleSettings.percent(context).collectAsState(initial = ScrobbleRule.DEFAULT_PERCENT)
    val seen by ScrobbleSettings.seen(context).collectAsState(initial = emptyList())
    val scrobblers = remember(installedScrobblers) { installedScrobblers ?: otherScrobblers(context) }
    val openProfile = {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(pairing.serverUrl.trimEnd('/') + "/#/profile")))
        } catch (ignored: ActivityNotFoundException) { /* no browser */ }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                colors = trobarTopAppBarColors(),
                title = { Text(stringResource(R.string.scrobble_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back_content_description))
                    }
                },
            )
        },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier
                    .then(adaptiveContentWidth())
                    .fillMaxHeight()
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!granted) {
                    OptIn(
                        nothingSent = nothingWouldBeSent(where),
                        fromFile = remember(fromFile) { fromFile ?: installedFromFile(context) },
                        onAllow = { openListenerSettings(context) },
                        openProfile = openProfile,
                        openAppInfo = { openAppSettings(context) },
                    )
                    return@Column
                }
                plays.error?.let { Notice(it, tag = "scrobble_write_error") }
                if (where?.keep == false) KeepOffNotice(canSwitch, openProfile, onKeep = { switch(true, null) })
                AppsSection(seen, appsOn, onSwitch = { pkg, on -> scope.launch { ScrobbleSettings.setAppOn(context, pkg, on) } })
                scrobblers.forEach { Notice(stringResource(R.string.scrobble_double_warning, it), tag = "scrobble_double") }
                WhereSections(where, canSwitch, enabled = !plays.writing, openProfile, switch)
                RulesSection(
                    musicOnly,
                    onMusicOnly = { on -> scope.launch { ScrobbleSettings.setMusicOnly(context, on) } },
                    percent,
                    onPercent = { p -> scope.launch { ScrobbleSettings.setPercent(context, p) } },
                )
                if (waiting > 0) {
                    Text(
                        pluralStringResource(R.plurals.scrobble_waiting, waiting, waiting),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("scrobble_waiting"),
                    )
                }
            }
        }
    }
}

@Composable
private fun AppsSection(seen: List<SeenApp>, appsOn: Set<String>, onSwitch: (String, Boolean) -> Unit) {
    val context = LocalContext.current
    val iconPx = with(LocalDensity.current) { APP_ICON_DP.dp.roundToPx() }
    SectionLabel(stringResource(R.string.scrobble_section_apps))
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            stringResource(if (seen.isEmpty()) R.string.scrobble_apps_none else R.string.scrobble_apps_explain),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
        )
        seen.forEachIndexed { i, app ->
            if (i > 0) HorizontalDivider(modifier = Modifier.padding(start = 54.dp))
            val label = remember(app.packageName) { appLabel(context, app.packageName) }
            val icon = remember(app.packageName, iconPx) { appIcon(context, app.packageName, iconPx) }
            val at = DateUtils.formatSameDayTime(
                app.lastPlayedMs, System.currentTimeMillis(), DateFormat.SHORT, DateFormat.SHORT,
            ).toString()
            SwitchRow(
                icon = Icons.Filled.Apps,
                label = label,
                description = if (app.sent > 0) {
                    pluralStringResource(R.plurals.scrobble_app_counted, app.sent, app.sent, at)
                } else {
                    stringResource(R.string.scrobble_app_seen, at)
                },
                checked = app.packageName in appsOn,
                onCheckedChange = { on -> onSwitch(app.packageName, on) },
                modifier = Modifier.testTag("scrobble_app_${app.packageName}"),
                // The app's own icon; the generic one when Android hides the app.
                leading = icon?.let {
                    {
                        Image(
                            it,
                            contentDescription = null,
                            modifier = Modifier.size(APP_ICON_DP.dp).testTag("scrobble_app_icon_${app.packageName}"),
                        )
                    }
                },
            )
        }
    }
}

@Composable
private fun ServicesSection(services: List<PlayService>?, openProfile: () -> Unit, enabled: Boolean, onSwitch: (String, Boolean) -> Unit) {
    SectionLabel(stringResource(R.string.scrobble_section_services))
    // Only a service whose account is set up can be switched here; the
    // others are connected on the server.
    val connected = services.orEmpty().filter { it.ready }
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        if (services == null || connected.isEmpty()) {
            Text(
                stringResource(if (services == null) R.string.scrobble_services_unknown else R.string.scrobble_services_none),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
        connected.forEachIndexed { i, service ->
            if (i > 0) HorizontalDivider(modifier = Modifier.padding(start = 54.dp))
            ServiceRow(service, enabled, onSwitch)
        }
        if (services != null && connected.size == services.size) return@ElevatedCard
        HorizontalDivider()
        TileRow(
            icon = Icons.AutoMirrored.Filled.OpenInNew,
            label = stringResource(if (connected.isEmpty()) R.string.scrobble_services_connect else R.string.scrobble_services_connect_more),
            value = stringResource(R.string.scrobble_services_change_where),
            onClick = openProfile,
        )
    }
}

/** Keeping plays is off on the account. From level 11 the notice itself
 * turns it back on; before, it opens the profile. */
@Composable
private fun KeepOffNotice(canSwitch: Boolean, openProfile: () -> Unit, onKeep: () -> Unit) {
    if (canSwitch) {
        Notice(stringResource(R.string.scrobble_keep_off_tap), onClick = onKeep, tag = "scrobble_keep_off")
    } else {
        Notice(stringResource(R.string.scrobble_keep_off), onClick = openProfile, tag = "scrobble_keep_off")
    }
}

/** Where plays go: switchable services and "Keep plays" from level 11,
 * the services read-only before. */
@Composable
private fun WhereSections(
    where: WherePlaysGo?,
    canSwitch: Boolean,
    enabled: Boolean,
    openProfile: () -> Unit,
    switch: (Boolean?, Pair<String, Boolean>?) -> Unit,
) {
    if (canSwitch) {
        ServicesSection(where?.services, openProfile, enabled = enabled) { name, on -> switch(null, name to on) }
        where?.let { AccountSection(it.keep, enabled = enabled) { on -> switch(on, null) } }
    } else {
        ReadOnlyServicesSection(where?.services, openProfile)
    }
}

/** "Keep plays": the account's own setting, for every device of it. Off
 * asks first; on does not. */
@Composable
private fun AccountSection(keep: Boolean, enabled: Boolean, onKeep: (Boolean) -> Unit) {
    var confirmOff by remember { mutableStateOf(false) }
    SectionLabel(stringResource(R.string.scrobble_section_account))
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        SwitchRow(
            icon = Icons.Filled.History,
            label = stringResource(R.string.scrobble_keep),
            description = stringResource(R.string.scrobble_keep_scope),
            checked = keep,
            onCheckedChange = if (enabled) { on -> if (on) onKeep(true) else confirmOff = true } else null,
            modifier = Modifier.testTag("scrobble_keep"),
        )
    }
    if (confirmOff) {
        AlertDialog(
            onDismissRequest = { confirmOff = false },
            title = { Text(stringResource(R.string.scrobble_keep_stop_title)) },
            text = { Text(stringResource(R.string.scrobble_keep_stop_text)) },
            confirmButton = {
                TextButton(onClick = { confirmOff = false; onKeep(false) }) {
                    Text(stringResource(R.string.scrobble_keep_stop_button), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmOff = false }) { Text(stringResource(R.string.cancel_button)) }
            },
            modifier = Modifier.testTag("scrobble_keep_confirm"),
        )
    }
}

@Composable
private fun RulesSection(musicOnly: Boolean, onMusicOnly: (Boolean) -> Unit, percent: Int, onPercent: (Int) -> Unit) {
    val context = LocalContext.current
    SectionLabel(stringResource(R.string.scrobble_section_rules))
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.scrobble_percent_label),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp),
        )
        SingleChoiceSegmentedButtonRow(
            // Five short labels: stretched across a tablet they read as one bar.
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp)
                .widthIn(max = PERCENT_ROW_MAX_WIDTH).fillMaxWidth()
                .testTag("scrobble_percent"),
        ) {
            val choices = ScrobbleRule.PERCENTS
            choices.forEachIndexed { i, p ->
                SegmentedButton(
                    selected = p == percent,
                    onClick = { onPercent(p) },
                    shape = SegmentedButtonDefaults.itemShape(index = i, count = choices.size),
                    modifier = Modifier.testTag("scrobble_percent_$p"),
                    icon = {},
                    label = { Text(stringResource(R.string.scrobble_percent_value, p), maxLines = 1) },
                )
            }
        }
        Text(
            stringResource(R.string.scrobble_percent_rule, percent),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp),
        )
        SwitchRow(
            icon = Icons.Filled.MusicNote,
            label = stringResource(R.string.scrobble_music_only),
            description = stringResource(R.string.scrobble_music_only_description),
            checked = musicOnly,
            onCheckedChange = onMusicOnly,
            modifier = Modifier.testTag("scrobble_music_only"),
        )
        HorizontalDivider()
        TileRow(
            icon = Icons.Filled.NotificationsActive,
            label = stringResource(R.string.scrobble_access),
            value = stringResource(R.string.scrobble_access_given),
            onClick = { openListenerSettings(context) },
        )
    }
}

@Composable
private fun ServiceRow(service: PlayService, enabled: Boolean, onSwitch: (String, Boolean) -> Unit) {
    val failing = service.on && service.error != null
    SwitchRow(
        icon = if (failing) Icons.Filled.Error else Icons.AutoMirrored.Filled.Send,
        label = SERVICE_NAMES[service.name] ?: service.name,
        description = stringResource(
            when {
                failing -> R.string.scrobble_service_failing
                service.on -> R.string.scrobble_service_on
                else -> R.string.scrobble_service_off
            },
        ),
        checked = service.on,
        onCheckedChange = if (enabled) { on -> onSwitch(service.name, on) } else null,
        modifier = Modifier.testTag("scrobble_service_${service.name}"),
    )
}

/** Where the account's plays go, as the server last answered, and the
 * changes the screen asks for. One change at a time: [writing] holds the
 * switches while one is on its way, a second is refused, and a read
 * started before a change never overwrites what the change answered. */
private class PlaysSwitcher(private val context: Context, private val pairing: Prefs.Pairing) {
    var where by mutableStateOf<WherePlaysGo?>(null)
        private set
    var writing by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var writes = 0

    private fun client() = AppApiPlaysClient(context, pairing.serverUrl, pairing.token)

    suspend fun read() {
        val before = writes
        val read = withContext(Dispatchers.IO) { runCatching { client().wherePlaysGo() }.getOrNull() }
        if (writes == before && !writing) where = read
    }

    fun switch(scope: CoroutineScope, keep: Boolean?, service: Pair<String, Boolean>?) {
        if (writing) return
        writing = true
        writes++
        error = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { client().switch(keep, service) } }
            result.onSuccess { where = it }
                .onFailure { error = requestFailure("switching where plays go", it, { id -> context.getString(id) }, R.string.app_api_unreachable) }
            writing = false
        }
    }
}

/** Below [APP_API_SWITCH_PLAYS]: the services as the server reads them,
 * switched on the server's profile. */
@Composable
private fun ReadOnlyServicesSection(services: List<PlayService>?, openProfile: () -> Unit) {
    SectionLabel(stringResource(R.string.scrobble_section_services))
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        if (services == null) {
            Text(
                stringResource(R.string.scrobble_services_unknown),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
        services?.forEach { ReadOnlyServiceRow(it) }
        HorizontalDivider()
        TileRow(
            icon = Icons.AutoMirrored.Filled.OpenInNew,
            label = stringResource(R.string.scrobble_services_change),
            value = stringResource(R.string.scrobble_services_change_where),
            onClick = openProfile,
        )
    }
}

@Composable
private fun ReadOnlyServiceRow(service: PlayService) {
    val failing = service.on && service.error != null
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).testTag("scrobble_service_${service.name}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(
            when {
                failing -> Icons.Filled.Error
                service.on -> Icons.Filled.CheckCircle
                else -> Icons.Filled.RadioButtonUnchecked
            },
            contentDescription = null,
            tint = when {
                failing -> MaterialTheme.colorScheme.error
                service.on -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.outline
            },
            modifier = Modifier.size(22.dp),
        )
        Column {
            Text(SERVICE_NAMES[service.name] ?: service.name, style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(
                    when {
                        failing -> R.string.scrobble_service_failing
                        service.on -> R.string.scrobble_service_on
                        else -> R.string.scrobble_service_off
                    },
                ),
                style = MaterialTheme.typography.labelSmall,
                color = if (failing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline,
            )
        }
    }
}

/** Why nothing would reach a service yet. */
internal enum class NothingSent { KEEP_OFF, NO_SERVICE }

/** Why nothing would reach a service yet, or null when something would,
 * or when the server doesn't say. */
internal fun nothingWouldBeSent(where: WherePlaysGo?): NothingSent? = when {
    where == null -> null
    !where.keep -> NothingSent.KEEP_OFF
    where.services.none { it.on } -> NothingSent.NO_SERVICE
    else -> null
}

/** Installed from an APK file: Android 13 and later grey out the
 * notification-access switch until the user allows restricted settings.
 * Trobar can't read the lock itself, only how it was installed. */
internal fun installedFromFile(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
    val source = try {
        context.packageManager.getInstallSourceInfo(context.packageName).packageSource
    } catch (ignored: PackageManager.NameNotFoundException) {
        return false
    }
    return source == PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE ||
        source == PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE
}

/** A short opt-in: what it does in two lines, what stops it working, the
 * button, and the details folded away. */
@Composable
internal fun OptIn(
    nothingSent: NothingSent?,
    fromFile: Boolean,
    onAllow: () -> Unit,
    openProfile: () -> Unit,
    openAppInfo: () -> Unit,
) {
    var details by remember { mutableStateOf(false) }
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.scrobble_optin_headline), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.scrobble_optin_body), style = MaterialTheme.typography.bodyMedium)
            Text(
                stringResource(R.string.scrobble_optin_android_claims),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("scrobble_optin_android_claims"),
            )
            Text(
                stringResource(R.string.scrobble_optin_android_settings),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("scrobble_optin_android_settings"),
            )
            when (nothingSent) {
                NothingSent.KEEP_OFF ->
                    Notice(stringResource(R.string.scrobble_optin_keep_off), onClick = openProfile, tag = "scrobble_optin_keep_off")
                NothingSent.NO_SERVICE ->
                    Notice(stringResource(R.string.scrobble_optin_no_service), onClick = openProfile, tag = "scrobble_optin_no_service")
                null -> {}
            }
            if (fromFile) LockedSwitchHelp(openAppInfo)
            Button(onClick = onAllow, modifier = Modifier.fillMaxWidth().testTag("scrobble_allow")) {
                Text(stringResource(R.string.scrobble_optin_allow))
            }
            TextButton(onClick = { details = !details }, modifier = Modifier.testTag("scrobble_optin_details")) {
                // The label wraps on a narrow screen or in French; without the
                // weight it takes the whole row and leaves the chevron no width.
                Text(stringResource(R.string.scrobble_optin_details), modifier = Modifier.weight(1f, fill = false))
                Icon(
                    if (details) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.testTag("scrobble_optin_details_chevron"),
                )
            }
            if (details) {
                // The fold opens at the bottom of a long card: bring what it
                // opened into view, or the tap looks like it did nothing.
                val opened = remember { BringIntoViewRequester() }
                LaunchedEffect(Unit) { opened.bringIntoView() }
                Column(
                    modifier = Modifier.bringIntoViewRequester(opened),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(stringResource(R.string.scrobble_optin_reads_label), style = MaterialTheme.typography.labelLarge)
                    Bullet(stringResource(R.string.scrobble_optin_reads))
                    Text(stringResource(R.string.scrobble_optin_never_label), style = MaterialTheme.typography.labelLarge)
                    Bullet(stringResource(R.string.scrobble_optin_never_1))
                    Bullet(stringResource(R.string.scrobble_optin_never_2))
                    Bullet(stringResource(R.string.scrobble_optin_never_3))
                    Text(
                        stringResource(R.string.scrobble_optin_android_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** The steps that unlock the switch Android greys out for an app installed
 * from a file. */
@Composable
private fun LockedSwitchHelp(openAppInfo: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth().testTag("scrobble_locked_help"),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.scrobble_locked_title), style = MaterialTheme.typography.labelLarge)
            Text(stringResource(R.string.scrobble_locked_steps), style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = openAppInfo, modifier = Modifier.testTag("scrobble_open_app_info")) {
                Text(stringResource(R.string.scrobble_locked_app_info))
            }
        }
    }
}

@Composable
private fun Bullet(text: String) {
    Row {
        Text("•", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Advice: another scrobbler installed, or plays the account doesn't keep.
 * Neither is a fault, so neither is red: red stays for what failed. */
@Composable
private fun Notice(text: String, tag: String, onClick: (() -> Unit)? = null) {
    val colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest)
    val content: @Composable () -> Unit = {
        Row(modifier = Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Outlined.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        }
    }
    val modifier = Modifier.fillMaxWidth().testTag(tag)
    if (onClick != null) Card(onClick = onClick, colors = colors, modifier = modifier) { content() }
    else Card(colors = colors, modifier = modifier) { content() }
}

/** An app's own icon in its row, the size of the generic icon. */
private const val APP_ICON_DP = 22
private val PERCENT_ROW_MAX_WIDTH = 480.dp
