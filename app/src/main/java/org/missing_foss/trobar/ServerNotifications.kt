// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "ServerNotifications"

/** What Home's card shows, and what it does: a seam for tests. */
class ServerNotificationsSource(
    val load: (Context, Prefs.Pairing) -> ServerNotifications = { context, pairing ->
        AppApiNotificationsClient(context, pairing.serverUrl, pairing.token).notifications()
    },
    val dismiss: (Context, Prefs.Pairing, ServerNotification) -> Unit = { context, pairing, n ->
        AppApiNotificationsClient(context, pairing.serverUrl, pairing.token).dismiss(n)
    },
    val open: (Context, String) -> Unit = { context, url ->
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    },
)

/** Home's list of the server's notifications: empty while the setting is off,
 * on a server below [APP_API_NOTIFICATIONS], or when there is nothing to
 * say. Read when Home shows and each time the app comes back to it. */
class ServerNotificationsHolder(
    private val context: Context,
    private val pairing: Prefs.Pairing,
    private val scope: CoroutineScope,
    private val source: ServerNotificationsSource,
) {
    var notes by mutableStateOf(ServerNotifications.NONE)
        private set

    fun reload() {
        scope.launch {
            notes = withContext(Dispatchers.IO) {
                try {
                    source.load(context, pairing)
                } catch (e: Exception) {
                    // Best effort: a failed read keeps what Home showed.
                    Log.w(TAG, "could not read the server's notifications: ${e.javaClass.simpleName}")
                    notes
                }
            }
        }
    }

    fun clear() {
        notes = ServerNotifications.NONE
    }

    /** Hidden at once; a failed dismissal reads the list again, so it shows. */
    fun dismiss(n: ServerNotification) {
        notes = ServerNotifications(notes.mine - n, notes.server - n)
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { source.dismiss(context, pairing, n) }.isSuccess
            }
            if (!ok) reload()
        }
    }

    fun open(n: ServerNotification) = source.open(context, serverPageUrl(pairing.serverUrl, n.url))
}

/** The holder Home reads, kept current with the setting and the server's level. */
@Composable
fun rememberServerNotifications(
    pairing: Prefs.Pairing,
    source: ServerNotificationsSource = remember { ServerNotificationsSource() },
): ServerNotificationsHolder {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val holder = remember(pairing) { ServerNotificationsHolder(context.applicationContext, pairing, scope, source) }
    val shown by remember(context) { Prefs.serverNotificationsShown(context) }.collectAsState(initial = false)
    val level by remember(context) { Prefs.appApi(context) }.collectAsState(initial = null)
    val wanted = shown && (level ?: 0) >= APP_API_NOTIFICATIONS
    var resumed by remember { mutableIntStateOf(0) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) resumed++ }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(holder, wanted, resumed) { if (wanted) holder.reload() else holder.clear() }
    return holder
}

@Composable
private fun severityColour(severity: String): Color = when (severity) {
    "error" -> MaterialTheme.colorScheme.error
    "warning" -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.outline
}

/** Home's first card while there is something to say. */
@Composable
fun ServerNotificationsCard(holder: ServerNotificationsHolder) {
    val notes = holder.notes
    ElevatedCard(modifier = Modifier.fillMaxWidth().testTag("server_notifications_card")) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp)) {
            Icon(Icons.Filled.Notifications, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text(
                stringResource(R.string.server_notif_card_title, notes.all.size),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
        Group(stringResource(R.string.server_notif_group_mine), notes.mine, holder)
        Group(stringResource(R.string.server_notif_group_server), notes.server, holder)
        Text(
            stringResource(R.string.server_notif_opens_browser),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 14.dp),
        )
    }
}

@Composable
private fun Group(label: String, notes: List<ServerNotification>, holder: ServerNotificationsHolder) {
    if (notes.isEmpty()) return
    // Headings only beside the server-wide group: a member's list is one
    // group, with none, as on the web bell.
    if (holder.notes.server.isNotEmpty()) {
        Text(
            label.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, top = 10.dp, bottom = 2.dp),
        )
    }
    notes.forEachIndexed { i, n ->
        if (i > 0) HorizontalDivider(modifier = Modifier.padding(start = 36.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().testTag("server_notification").clickable { holder.open(n) }
                .padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
        ) {
            Box(modifier = Modifier.size(8.dp).background(severityColour(n.severity), CircleShape))
            Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                Text(n.title, style = MaterialTheme.typography.bodyMedium)
                if (n.detail.isNotEmpty()) {
                    Text(n.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            IconButton(onClick = { holder.dismiss(n) }, modifier = Modifier.testTag("server_notification_dismiss")) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.server_notif_dismiss))
            }
        }
    }
}

/** Settings' tile value for the two switches. */
@Composable
fun serverNotificationsTileValue(): String {
    val context = LocalContext.current
    val shown by remember(context) { Prefs.serverNotificationsShown(context) }.collectAsState(initial = false)
    val posted by remember(context) { Prefs.serverNotificationsPosted(context) }.collectAsState(initial = false)
    return stringResource(
        when {
            posted -> R.string.server_notif_tile_on
            shown -> R.string.server_notif_tile_in_app
            else -> R.string.server_notif_tile_off
        },
    )
}

/** Settings → Server notifications: two switches, both off by default. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerNotificationsScreen(pairing: Prefs.Pairing, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val notificationAccess = LocalNotificationAccess.current
    val shown by remember(context) { Prefs.serverNotificationsShown(context) }.collectAsState(initial = false)
    val posted by remember(context) { Prefs.serverNotificationsPosted(context) }.collectAsState(initial = false)
    var allowed by remember { mutableStateOf(notificationAccess.allowedNow(context)) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) allowed = notificationAccess.allowedNow(context)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                colors = trobarTopAppBarColors(),
                title = { Text(stringResource(R.string.server_notif_settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back_content_description))
                    }
                },
            )
        },
    ) { innerPadding ->
        AppApiGate(pairing, APP_API_NOTIFICATIONS) {
            Box(modifier = Modifier.fillMaxSize().padding(innerPadding), contentAlignment = Alignment.TopCenter) {
                Column(
                    modifier = Modifier.then(adaptiveContentWidth()).fillMaxHeight().padding(16.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                        SwitchRow(
                            icon = Icons.Filled.Notifications,
                            label = stringResource(R.string.server_notif_switch_in_app),
                            description = stringResource(R.string.server_notif_switch_in_app_desc),
                            checked = shown,
                            onCheckedChange = { on -> scope.launch { Prefs.setServerNotificationsShown(context, on) } },
                            modifier = Modifier.testTag("server_notifications_shown"),
                        )
                        if (shown) {
                            HorizontalDivider(modifier = Modifier.padding(start = 54.dp))
                            SwitchRow(
                                icon = if (posted && !allowed) Icons.Filled.NotificationsOff else Icons.Filled.NotificationsActive,
                                label = stringResource(R.string.server_notif_switch_android),
                                description = stringResource(
                                    if (posted && !allowed) R.string.server_notif_android_off
                                    else R.string.server_notif_switch_android_desc),
                                checked = posted,
                                onCheckedChange = { on ->
                                    scope.launch { Prefs.setServerNotificationsPosted(context, on) }
                                    // On, but Android has them off for the app: its page is where that changes.
                                    if (on && !allowed) notificationAccess.openSettings(context)
                                },
                                modifier = Modifier.testTag("server_notifications_posted"),
                            )
                        }
                    }
                    Text(
                        stringResource(R.string.server_notif_settings_explain),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
