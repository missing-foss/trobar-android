// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later

package org.missing_foss.trobar

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/**
 * For a phone enrolled before the update: the server is on the local network
 * and Android 17 now wants the local-network permission. Shown on Home and in
 * Settings while the probe says so. Allow asks; once granted the probe runs
 * again and a sync starts. When Android refuses without showing its dialog
 * (refused twice before), Allow opens Trobar's page in Android's settings
 * instead; a refusal given in the dialog leaves it at that ([RefusalWatch]).
 *
 * The sync is started in the activity's scope, not one of the banner's own:
 * [onGranted] takes the banner away, and a scope of its composition would be
 * cancelled with it, possibly before the sync was even asked for.
 */
@Composable
fun LocalNetworkBanner(onGranted: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val refusal = rememberRefusalWatch()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            val app = context.applicationContext
            (context.findActivity() as? ComponentActivity)?.lifecycleScope?.launch { LocalNetworkPause.afterGrant(app) }
            onGranted()
        } else if (refusal.refusedWithoutAsking(granted)) {
            openAppSettings(context)
        }
    }
    Card(
        modifier = modifier.fillMaxWidth().testTag("local_network_banner"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.local_network_paused_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
                stringResource(R.string.local_network_paused_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Button(onClick = { refusal.launch(launcher, LocalNetwork.PERMISSION) }) {
                Text(stringResource(R.string.local_network_allow))
            }
        }
    }
}

internal fun openAppSettings(context: Context) {
    context.startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** What Settings needs about the local-network permission; a seam for its
 * tests, like NotificationAccess: revoking a runtime permission kills the
 * app's process, and the instrumentation with it. */
class LocalNetworkAccess(
    val applies: () -> Boolean = { LocalNetwork.applies() },
    val allowedNow: (Context) -> Boolean = LocalNetwork::granted,
    val hostIsLocal: (String) -> Boolean = { LocalNetwork.hostIsLocal(it) },
)

/**
 * Whether reaching [serverUrl] waits on the permission: Android 17, a server
 * on the local network, and the permission not held. A request made then only
 * runs into the connect timeout, so screens check this first and leave the
 * explaining to [LocalNetworkBanner]. Resolving the host is a network call:
 * call this off the main thread.
 */
fun LocalNetworkAccess.blocks(context: Context, serverUrl: String): Boolean {
    val host = Uri.parse(serverUrl).host.orEmpty()
    return applies() && host.isNotEmpty() && !allowedNow(context) && hostIsLocal(host)
}

/** Settings, Home and the App API gate read this; only tests provide another. */
val LocalLocalNetworkAccess = staticCompositionLocalOf { LocalNetworkAccess() }

