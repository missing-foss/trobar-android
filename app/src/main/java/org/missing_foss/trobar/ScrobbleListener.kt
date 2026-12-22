// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

private const val TAG = "ScrobbleListener"

/** Media3's key for the type a player declares, as it reaches a platform
 * MediaController's metadata. */
internal const val MEDIA_TYPE_KEY = "androidx.media3.session.EXTRAS_KEY_MEDIA_TYPE_COMPAT"

/** What a session's metadata says about the item, or null when it gives no
 * artist or title. */
internal fun sessionItem(m: MediaMetadata?): SessionItem? {
    m ?: return null
    val artist = m.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() }
        ?: m.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)?.takeIf { it.isNotBlank() }
        ?: return null
    val title = m.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() } ?: return null
    return SessionItem(
        artist = artist,
        title = title,
        album = m.getString(MediaMetadata.METADATA_KEY_ALBUM)?.takeIf { it.isNotBlank() },
        durationMs = m.getLong(MediaMetadata.METADATA_KEY_DURATION).takeIf { it > 0 },
        mediaType = if (m.containsKey(MEDIA_TYPE_KEY)) m.getLong(MEDIA_TYPE_KEY) else null,
        genre = m.getString(MediaMetadata.METADATA_KEY_GENRE),
    )
}

/**
 * What one session change does. Playing is noted for any app, so it can be
 * listed ([noteSeen]); for an app left off ([on] false) that is all, and
 * [metadata] is never called. For an app switched on, the item and position
 * go to [tracker]. Returns whether the tracker was fed.
 */
internal fun feedSession(
    on: Boolean,
    state: PlaybackState?,
    metadata: () -> MediaMetadata?,
    tracker: PlayTracker,
    noteSeen: () -> Unit,
): Boolean {
    val playing = state?.state == PlaybackState.STATE_PLAYING
    if (playing) noteSeen()
    if (!on) return false
    tracker.onItem(sessionItem(metadata()), playing)
    state?.let { tracker.onPosition(it.position, playing) }
    return true
}

/**
 * One app's media session, as the listener follows it. Whether the app is
 * on is worked out here, at each change, from [appsOn] (the apps the person
 * switched on); [state] and [metadata] are the session's reads, and
 * [metadata] is read only for an app that is on ([feedSession]).
 */
internal class SessionFeed(
    val app: String,
    private val appsOn: () -> Set<String>,
    private val state: () -> PlaybackState?,
    private val metadata: () -> MediaMetadata?,
    val tracker: PlayTracker,
    private val noteSeen: () -> Unit,
) {
    val on: Boolean get() = app in appsOn()

    /** One session change; whether the tracker was fed. */
    fun feed(): Boolean = feedSession(on, state(), metadata, tracker, noteSeen)
}

/**
 * Follows other apps' media sessions. Android grants this through
 * "notification access", but no notification is ever read: the service only
 * asks for the active media sessions. For an app the person left off, only
 * its package name and whether it is playing are used, to list it; for an
 * app they switched on, the item's artist, title, album, length, type and
 * genre feed a [PlayTracker], and a play that counts goes into the queue.
 */
class ScrobbleListenerService : NotificationListenerService() {
    private var scope: CoroutineScope? = null
    private var sessions: MediaSessionManager? = null
    private val watchers = mutableMapOf<MediaSession, Watcher>()
    private val onSessions = MediaSessionManager.OnActiveSessionsChangedListener { follow(it.orEmpty()) }

    private class MediaSession(val token: android.media.session.MediaSession.Token) {
        override fun equals(other: Any?) = other is MediaSession && other.token == token
        override fun hashCode() = token.hashCode()
    }

    private inner class Watcher(val controller: MediaController) : MediaController.Callback() {
        val app: String = controller.packageName
        val session = SessionFeed(
            app,
            { appsOn },
            { controller.playbackState },
            { controller.metadata },
            settings.tracker(appLabel(this@ScrobbleListenerService, app)),
        ) { noteSeen(app, counted = false) }
        val tracker get() = session.tracker
        val on get() = session.on

        override fun onMetadataChanged(metadata: MediaMetadata?) = feed()
        override fun onPlaybackStateChanged(state: PlaybackState?) = feed()
        override fun onSessionDestroyed() = feed()

        fun feed() {
            if (session.feed()) check(this)
        }
    }

    private val settings = TrackerSettings()
    private var appsOn: Set<String> = emptySet()

    override fun onListenerConnected() {
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scope = it }
        val manager = getSystemService(MediaSessionManager::class.java).also { sessions = it }
        val me = ComponentName(this, ScrobbleListenerService::class.java)
        settings.follow(s, ScrobbleSettings.musicOnly(applicationContext), ScrobbleSettings.percent(applicationContext))
        s.launch {
            ScrobbleSettings.appsOn(applicationContext).collect { now ->
                val before = appsOn
                appsOn = now
                watchers.values.forEach { w ->
                    val wasOn = w.app in before
                    if (w.on && !wasOn) w.feed()
                    if (!w.on) w.tracker.onItem(null, playing = false)
                }
            }
        }
        try {
            manager.addOnActiveSessionsChangedListener(onSessions, me)
            follow(manager.getActiveSessions(me))
        } catch (e: SecurityException) {
            Log.w(TAG, "no access to media sessions: ${e.message}")
        }
        s.launch { tickWhilePlaying() }
    }

    override fun onListenerDisconnected() = stop()

    override fun onDestroy() {
        stop()
        super.onDestroy()
    }

    private fun stop() {
        sessions?.removeOnActiveSessionsChangedListener(onSessions)
        watchers.values.forEach { it.controller.unregisterCallback(it) }
        watchers.clear()
        scope?.cancel()
        scope = null
    }

    private fun follow(controllers: List<MediaController>) {
        val now = controllers.filter { it.packageName != packageName }.associateBy { MediaSession(it.sessionToken) }
        (watchers.keys - now.keys).forEach { gone -> watchers.remove(gone)?.let { it.controller.unregisterCallback(it) } }
        for ((key, controller) in now) {
            if (key in watchers) continue
            val w = Watcher(controller)
            watchers[key] = w
            controller.registerCallback(w)
            w.feed()
        }
    }

    /** A playing item can reach its threshold with no session change, so
     * every few seconds the playing ones are checked. */
    private suspend fun tickWhilePlaying() {
        while (scope?.isActive == true) {
            delay(TICK_MS)
            watchers.values.filter { it.on }.forEach { check(it) }
        }
    }

    private fun check(w: Watcher) {
        val play = w.tracker.tick() ?: return
        val context = applicationContext
        scope?.launch(Dispatchers.IO) {
            OtherAppPlayQueue.of(context).add(play)
            ScrobbleSettings.noteSeen(context, w.app, System.currentTimeMillis(), counted = true)
            OtherAppPlaysFlushWorker.schedule(context)
        }
    }

    private val lastSeenWrite = mutableMapOf<String, Long>()

    /** At most one write a minute per app while it plays. */
    private fun noteSeen(app: String, counted: Boolean) {
        val now = System.currentTimeMillis()
        if (!counted && now - (lastSeenWrite[app] ?: 0L) < SEEN_WRITE_MS) return
        lastSeenWrite[app] = now
        val context = applicationContext
        scope?.launch(Dispatchers.IO) { ScrobbleSettings.noteSeen(context, app, now, counted) }
    }

    companion object {
        private const val TICK_MS = 5_000L
        private const val SEEN_WRITE_MS = 60_000L

        /** Whether the person gave Trobar notification access. */
        fun allowed(context: Context): Boolean {
            val me = ComponentName(context, ScrobbleListenerService::class.java).flattenToString()
            val list = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
            return list.split(':').any { it == me }
        }
    }
}

/** Scrobbler apps the manifest lets Trobar see. Keep in step with its
 * <queries>; an app missing here just gets no warning. */
internal val KNOWN_SCROBBLERS = listOf("com.arn.scrobble", "com.adam.aslfms", "org.listenbrainz.android")

/** The names of the known scrobblers installed on this phone. */
internal fun otherScrobblers(context: Context): List<String> = KNOWN_SCROBBLERS.mapNotNull { pkg ->
    try {
        context.packageManager.getApplicationInfo(pkg, 0)
        appLabel(context, pkg)
    } catch (ignored: PackageManager.NameNotFoundException) {
        null
    }
}

/** The name an app shows, or its package name when Android doesn't let
 * Trobar see it. */
internal fun appLabel(context: Context, packageName: String): String {
    val label = try {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0))
    } catch (ignored: PackageManager.NameNotFoundException) {
        null
    }
    return labelOrPackage(packageName, label)
}

/** [label] when there is one to show; the package name is the last resort. */
internal fun labelOrPackage(packageName: String, label: CharSequence?): String =
    label?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: packageName

/** The icon an app shows, at [sizePx] square, or null when Android doesn't
 * let Trobar see the app. */
internal fun appIcon(context: Context, packageName: String, sizePx: Int): ImageBitmap? = try {
    context.packageManager.getApplicationIcon(packageName).toBitmap(sizePx, sizePx).asImageBitmap()
} catch (ignored: PackageManager.NameNotFoundException) {
    null
}

/** Sends the queued plays soon after one counts, once there is a network,
 * without waiting for the next sync. */
class OtherAppPlaysFlushWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val pairing = (Prefs.pairing(applicationContext).firstOrNull() as? Prefs.PairingState.Paired)?.pairing
            ?: return Result.success()
        OtherAppPlaySender.flush(applicationContext, pairing)
        return Result.success()
    }

    companion object {
        private const val NAME = "other_app_plays_flush"
        private const val DELAY_MIN = 10L

        /** Keeps one pending flush: plays counted meanwhile go with it. */
        fun schedule(context: Context) {
            val request = OneTimeWorkRequestBuilder<OtherAppPlaysFlushWorker>()
                .setInitialDelay(DELAY_MIN, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.KEEP, request)
        }
    }
}
