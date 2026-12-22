// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.pm.PackageInfoCompat
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.luminance
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.woheller69.freeDroidWarn.FreeDroidWarn


class MainActivity : ComponentActivity() {
    // A link shared from another app, waiting for the paired app to take it.
    // Held here, not in the composition, so it survives the pairing screens.
    private var sharedLink by mutableStateOf<String?>(null)
    // The local-network notification's tap, until the shell shows the banner.
    private var localNetworkAsk by mutableStateOf(false)
    // The dialog the notification's tap opens. A grant needs nothing here:
    // onResume, which follows the dialog, starts the paused sync. Once
    // Android stops showing the dialog (refused twice), it refuses without
    // asking: open Trobar's page in Android's settings instead, as the
    // banner's Allow does. A refusal given in the dialog is left at that.
    private val localNetworkRefusal = RefusalWatch(lifecycle)
    private val localNetworkPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (localNetworkRefusal.refusedWithoutAsking(granted)) openAppSettings(this)
        }

    /** The tap on the notification about tracks deleted from the phone:
     * the shell opens the question (TakeMissingQuestion). */
    private fun takeMissingTap(intent: Intent) {
        if (!intent.getBooleanExtra(SyncWorker.EXTRA_ASK_MISSING, false)) return
        intent.removeExtra(SyncWorker.EXTRA_ASK_MISSING)
        lifecycleScope.launch { Prefs.setMissingQuestion(this@MainActivity, Prefs.MISSING_FROM_NOTIFICATION) }
    }

    private fun takeLocalNetworkTap(intent: Intent) {
        if (!intent.getBooleanExtra(LocalNetworkPause.EXTRA_ASK, false)) return
        intent.removeExtra(LocalNetworkPause.EXTRA_ASK)
        localNetworkAsk = true
        if (!LocalNetwork.granted(this)) {
            localNetworkRefusal.launch(localNetworkPermission, LocalNetwork.PERMISSION)
        }
    }

    // Registered on the Activity, not in the folder picker's composition:
    // saving the folder replaces that screen while the prompt is still up.
    // Nothing to do with the answer; Settings reads the current state.
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    /** Asks for the notification permission once, on Android 13 and later,
     * where the sync's progress notification needs it. A refusal changes
     * nothing else: the sync runs the same, without the notification. */
    private fun askForNotificationsOnce() {
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        lifecycleScope.launch {
            if (!shouldAskForNotifications(Build.VERSION.SDK_INT, granted,
                    Prefs.notificationPromptDone(this@MainActivity))) return@launch
            Prefs.setNotificationPromptDone(this@MainActivity)
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // API 26-32: the in-app language choice is applied here; see AppLanguage.
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            sharedLink = sharedLinkOf(intent)
            takeLocalNetworkTap(intent)
            takeMissingTap(intent)
        }
        // Upgrade any legacy plaintext token to Keystore-encrypted at rest.
        lifecycleScope.launch { Prefs.migrateTokenIfNeeded(this@MainActivity) }
        warnAboutCertifiedDevices()
        LauncherIcon.followSettingWhenAppLeaves(applicationContext)
        // Edge to edge on every API level, as Android 15 enforces it from
        // targetSdk 35: the screens pad for the bars themselves. The bars'
        // icon colour follows the app's own theme below, not the system's.
        enableEdgeToEdge()
        setContent {
            val dynamicColor by Prefs.useDynamicColor(this).collectAsState(initial = false)
            val windowSizeClass = calculateWindowSizeClass(this)
            // #54: phones are portrait-only; large screens (tablets, foldables)
            // are left system-managed and resizable. That's the direction the
            // platform is forcing anyway — Android 16 ignores an app's
            // orientation on large screens at targetSdk 36, and Android 17 drops
            // the opt-out — so this is ready ahead of the targetSdk bump.
            // Leaving large screens UNSPECIFIED (no requestedOrientation churn)
            // is also what kills the earlier tablet flicker.
            val isCompact =
                windowSizeClass.widthSizeClass == WindowWidthSizeClass.Compact
            LaunchedEffect(isCompact) {
                requestedOrientation = if (isCompact) {
                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
            }
            // Nothing is drawn until the stored theme is read, so a Nuèch or
            // Contraste user never sees a frame of Troubadour first.
            val brandKey by Prefs.brandTheme(this).collectAsState(initial = null)
            val brand = brandKey?.let { BrandTheme.of(it) } ?: return@setContent
            TrobarTheme(brand = brand, dynamicColor = dynamicColor) {
                // Dark icons on a light theme, light ones on a dark theme
                // (Nuèch, or a theme following a dark system).
                val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
                LaunchedEffect(darkTheme) {
                    val bars = if (darkTheme) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                    }
                    enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
                }
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    CompositionLocalProvider(
                        LocalWindowWidthSizeClass provides windowSizeClass.widthSizeClass,
                        LocalWindowHeightSizeClass provides windowSizeClass.heightSizeClass,
                    ) {
                        AppRoot()
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        sharedLinkOf(intent)?.let { sharedLink = it }
        takeLocalNetworkTap(intent)
        takeMissingTap(intent)
    }

    // Allowed anywhere (the banner, the tap's dialog, Android's settings): a
    // sync the permission paused starts now, not with the next periodic run.
    override fun onResume() {
        super.onResume()
        lifecycleScope.launch { LocalNetworkPause.resumeIfAllowed(applicationContext) }
    }

    @Composable
    fun AppRoot() {
        // #101: PairingState distinguishes "never paired" from "paired, but
        // the token can't be decrypted" — collectAsState's own `initial`
        // (before DataStore's first real emission) is the only remaining
        // `null`, since Prefs.pairing() itself never emits one.
        val pairingState by Prefs.pairing(this).collectAsState(initial = null)
        val treeUri by Prefs.treeUri(this).collectAsState(initial = null)
        // Set on CredentialsUnreadableScreen's "Pair again" tap and checked
        // ahead of the plain NotPaired branch below, so the wizard still
        // opens pre-filled with the (still-known) server URL even once the
        // state itself has moved on from TokenUnreadable.
        var repairServerUrl by remember { mutableStateOf<String?>(null) }
        val state = pairingState // local val: `by` delegates don't smart-cast

        when {
            state == null -> Unit // still loading prefs, render nothing yet
            repairServerUrl != null -> EnrollmentWizard(
                initialServerUrl = repairServerUrl!!,
                onEnrolled = { url, token ->
                    lifecycleScope.launch {
                        Prefs.setPairing(this@MainActivity, url, token)
                        Prefs.setRecoveryPending(this@MainActivity, true)
                    }
                    repairServerUrl = null
                },
            )
            state is Prefs.PairingState.NotPaired -> EnrollmentWizard(onEnrolled = { url, token ->
                lifecycleScope.launch {
                    Prefs.setPairing(this@MainActivity, url, token)
                    // #34: the first sync checks the (soon-to-be-picked) folder
                    // for an existing library and runs recovery if found.
                    Prefs.setRecoveryPending(this@MainActivity, true)
                }
            })
            state is Prefs.PairingState.TokenUnreadable -> CredentialsUnreadableScreen(
                serverUrl = state.serverUrl,
                onRepair = { url -> repairServerUrl = url },
            )
            treeUri == null -> FolderPickerScreen(onPicked = { uri ->
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
                lifecycleScope.launch {
                    Prefs.setTreeUri(this@MainActivity, uri.toString())
                    SyncWorker.schedulePeriodic(this@MainActivity)
                }
                askForNotificationsOnce()
            })
            else -> PairedApp(
                pairing = (state as Prefs.PairingState.Paired).pairing,
                treeUri = treeUri!!,
                host = HostActions(
                    onServerUrlChanged = { url -> lifecycleScope.launch { Prefs.setServerUrl(this@MainActivity, url) } },
                    onFolderChanged = { newUri ->
                        try {
                            contentResolver.releasePersistableUriPermission(
                                Uri.parse(treeUri),
                                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                            )
                        } catch (ignored: Exception) { /* already gone — fine */ }
                        contentResolver.takePersistableUriPermission(
                            newUri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                        )
                        lifecycleScope.launch { Prefs.setTreeUri(this@MainActivity, newUri.toString()) }
                    },
                    onUnpair = { lifecycleScope.launch { SyncWorker.unpair(this@MainActivity) } },
                    // #34: Re-enroll on a persistent 401 — clear the (now-orphaned)
                    // pairing to return to pairing/enrollment; the local library +
                    // folder stay, which the recovery flow (part 3) builds on.
                    onReEnroll = { lifecycleScope.launch { SyncWorker.unpair(this@MainActivity) } },
                ),
                sharedLink = SharedLinkIn(sharedLink) { sharedLink = null },
                localNetworkAsk = LocalNetworkAskIn(localNetworkAsk) { localNetworkAsk = false },
            )
        }
    }

    /**
     * #21: tells sideloading users that Google's developer-verification
     * requirement will stop this app working on certified Android devices.
     *
     * Fires on the first launch after each version bump. That cadence is the
     * library's contract rather than a choice made here: it records the version
     * code it last warned for and shows the dialog whenever the running one is
     * higher, so the warning returns with every release until the requirement
     * itself goes away.
     *
     * The version code comes from PackageInfo, not BuildConfig: only `compose`
     * is enabled in this module's `buildFeatures`, so the upstream sample's
     * `BuildConfig.VERSION_CODE` does not exist here and enabling a build
     * feature for one call would be the larger change. PackageInfoCompat covers
     * the API 28 long-version split; narrowing to Int matches the library's
     * signature and is safe for a code that is hand-incremented.
     */
    private fun warnAboutCertifiedDevices() {
        val info = packageManager.getPackageInfo(packageName, 0)
        FreeDroidWarn.showWarningOnUpgrade(this, PackageInfoCompat.getLongVersionCode(info).toInt())
    }
}
