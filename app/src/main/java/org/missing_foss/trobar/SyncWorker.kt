// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.app.PendingIntent
import android.content.Intent
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Runs on WorkManager rather than a plain Activity-scoped coroutine —
 * deliberately, even for a manual "tap to sync" trigger. A large FLAC
 * (the kind this app handles by design) can take long enough to download
 * that a screen-off or backgrounded app gets its socket torn down by the
 * OS ("Software caused connection abort", seen directly in production:
 * the same 51MB track was re-requested 3 times in 19s, each download
 * getting cut off). WorkManager's background execution guarantees are
 * exactly what avoids that — a bare coroutine tied to Activity/Compose
 * lifecycle does not survive the screen turning off. */
class SyncWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    /** Sync now stopped before anything to ask about [missing]: store them,
     * open the question, and drop the progress notification. */
    private suspend fun stoppedToAsk(missing: List<TrackRef>): Result {
        askAboutMissing(applicationContext, missing)
        NotificationManagerCompat.from(applicationContext).cancel(NOTIFICATION_ID)
        return Result.success(workDataOf(KEY_WAITS_FOR_ANSWER to missing.size))
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        // #101: any non-Paired outcome (never paired, or a token that can't
        // be decrypted) is equally "can't sync" for a background worker —
        // no user is present to act on the distinction the way the UI does.
        val pairingState = Prefs.pairing(applicationContext).firstOrNull()
        val pairing = (pairingState as? Prefs.PairingState.Paired)?.pairing
            ?: return@withContext Result.failure()
        val treeUri = Prefs.treeUri(applicationContext).firstOrNull() ?: return@withContext Result.failure()
        // Android 17 and a server on the local network without the permission:
        // the connection would only time out. A worker can't ask, so it says so
        // and stops; the next run checks again.
        val host = Uri.parse(pairing.serverUrl).host.orEmpty()
        if (host.isNotEmpty() && LocalNetwork.mustAsk(applicationContext, host)) {
            Prefs.setLocalNetworkPaused(applicationContext, true)
            notifyLocalNetworkNeeded(applicationContext)
            return@withContext Result.failure(workDataOf(KEY_ERROR to ERROR_LOCAL_NETWORK))
        }
        // Past the check: whatever paused an earlier run is over.
        if (Prefs.localNetworkPaused(applicationContext)) {
            Prefs.setLocalNetworkPaused(applicationContext, false)
            cancelLocalNetworkNotice(applicationContext)
        }
        val nomediaEnabled = Prefs.nomediaEnabled(applicationContext).firstOrNull() ?: false
        val recoveryPending = Prefs.recoveryPending(applicationContext).firstOrNull() ?: false
        val isManual = inputData.getBoolean(KEY_IS_MANUAL, false)
        val missingSetting = Prefs.missingFileBehavior(applicationContext).firstOrNull() ?: Prefs.MISSING_ASK

        // Promotes this work to a foreground service with a visible,
        // ongoing notification — the strongest signal Android has for "do
        // not kill this process". Plain WorkManager jobs are *supposed* to
        // survive the app being swiped away, but several OEM skins (and
        // likely a DAP's minimal/customized Android build) kill background
        // work anyway despite that contract — foreground services are far
        // better protected against that class of aggressive process kill.
        val promoter = ForegroundPromoter { setForeground(it) }
        promoter.promote(buildForegroundInfo(applicationContext, 0, 0))

        val api = ApiClient(applicationContext, pairing.serverUrl, pairing.token)
        val answerStep = try {
            answerThenMissingBehavior(applicationContext, api, missingSetting, inputData)
        } catch (e: IOException) {
            val error = requestFailure("answering about the deleted tracks", e, applicationContext::getString)
            return@withContext Result.failure(workDataOf(KEY_ERROR to error))
        }
        val throttle = ProgressThrottle(PROGRESS_MIN_INTERVAL_MS)
        var plan: SyncPlan? = null
        val result = SyncEngine.run(applicationContext, api, treeUri, nomediaEnabled, answerStep.behavior,
            recoveryPending) { p ->
            p.plan?.let { plan = it }
            // Downloads run in parallel, each reporting per track: posting
            // every one hits NotificationManager's rate limit and holds a
            // download thread on it, so updates are spaced out.
            if (throttle.due(p.done, p.total, p.scanning, SystemClock.elapsedRealtime(), p.checking)) {
                // setProgress/setForeground are suspend; this callback isn't
                // (SyncEngine.run calls it from plain code) — already on a
                // background dispatcher here, so blocking briefly is fine.
                runBlocking {
                    setProgress(workDataOf(
                        KEY_DONE to p.done, KEY_TOTAL to p.total, KEY_SCANNING to p.scanning, KEY_CHECKING to p.checking,
                        KEY_PLAN_TRACKS to plan?.tracks, KEY_PLAN_BYTES to plan?.bytes, KEY_PLAN_FREE to plan?.freeBytes,
                    ))
                    promoter.promote(buildForegroundInfo(applicationContext, p.done, p.total, p.scanning, plan, p.checking))
                }
            }
        }

        // Sync now stopped before anything else to ask about the tracks
        // deleted from the phone: the app shows the question, and the sync
        // starts again once it is answered. Nothing ran to record.
        if (result.waitsForAnswer) return@withContext stoppedToAsk(result.missingTracks)

        // What the sync wrote or removed, told to the media index so players
        // that read MediaStore see it now; best-effort, like the rest here.
        try {
            MediaIndex.afterSync(applicationContext, Uri.parse(treeUri), result.changedPaths, nomediaEnabled)
        } catch (ignored: Exception) { /* the files are there either way */ }

        keepMissing(applicationContext, result, isManual, answerStep.answered)

        storageStatsForTree(applicationContext, Uri.parse(treeUri))?.let { stats ->
            // result.foreignBytes is null when the folder could not be
            // measured this run, and is passed straight through as null --
            // the server then keeps whatever it already had instead of
            // being told the folder is empty. Not defaulted to 0 here, and
            // that is the whole point of it being nullable.
            try {
                api.reportStorage(stats.freeBytes, stats.totalBytes, result.foreignBytes, spaceReserve(stats.totalBytes))
            } catch (ignored: Exception) { /* best-effort, not fatal */ }
        }

        // #239/#81/#85: keep the local provenance DB current, then replay
        // anything not yet acknowledged — both best-effort, run regardless
        // of whether the file sync above succeeded (independent of it; a
        // SAF write failure shouldn't also block fingerprint bookkeeping).
        ProvenanceStore(applicationContext).use { store ->
            try {
                // Tracks that left the device since the last full walk.
                result.heldTrackIds?.let { store.prune(it) }
                syncProvenanceFingerprints(api, store)
                pushPendingProvenance(api, store)
            } catch (ignored: Exception) { /* best-effort — try again next sync */ }
        }

        Prefs.recordSyncResult(applicationContext, System.currentTimeMillis(), result.error, result.failed, result.failures)
        // A sync with no error counts toward the thank-you card on Home, and is
        // reported to the server, which counts every device for its own card.
        // Best-effort: an older server's 404, or a dropped connection, never
        // fails a sync that already succeeded.
        if (result.error == null) {
            Prefs.countSuccessfulSync(applicationContext)
            try {
                api.reportSyncCompleted()
            } catch (ignored: Exception) { /* older server, or offline */ }
        }
        // The server's new notifications, when Settings has them posted (#737):
        // checked here, at a sync, and nowhere on a timer.
        ServerNotificationPoster.afterSync(applicationContext, pairing)
        // Other apps' plays go out whenever the server is reachable, a sync
        // with errors included; they wait on a server below level 8.
        // Best-effort, like the steps above: it never fails the sync.
        try {
            OtherAppPlaySender.flush(applicationContext, pairing)
        } catch (ignored: Exception) { /* they stay queued for the next sync */ }
        NotificationManagerCompat.from(applicationContext).cancel(NOTIFICATION_ID)

        val output = workDataOf(
            KEY_DOWNLOADED to result.downloaded, KEY_DELETED to result.deleted,
            KEY_FAILED to result.failed, KEY_ERROR to result.error,
            KEY_STILL_MISSING to result.stillMissing.size,
            KEY_GONE to result.goneHeld.size + result.goneNoCopy.size,
        )
        when (outcome(result, isManual)) {
            Outcome.SUCCESS -> Result.success(output)
            Outcome.FAILURE -> Result.failure(output)
            Outcome.RETRY -> Result.retry()
        }
    }

    companion object {
        enum class Outcome { SUCCESS, FAILURE, RETRY }

        /** What a finished run tells WorkManager. */
        internal fun outcome(result: SyncResult, isManual: Boolean): Outcome = when {
            result.error == null -> Outcome.SUCCESS
            isManual -> Outcome.FAILURE // surface immediately, no silent background retry
            // Retrying a refused token only repeats the refusal: stop until
            // the user re-enrolls (which cancels this work, see unpair()).
            result.unauthorized -> Outcome.FAILURE
            else -> Outcome.RETRY
        }

        const val PERIODIC_WORK_NAME = "trobar-periodic"
        const val RETRY_BACKOFF_MINUTES = 15L
        private const val PERIODIC_INTERVAL_HOURS = 6L
        const val MANUAL_WORK_NAME = "trobar-manual"
        const val KEY_IS_MANUAL = "is_manual"
        // Sync now after Not now: the tracks deleted from the phone are
        // left as they are, and not asked about in this run.
        const val KEY_LEAVE_MISSING = "leave_missing"
        const val KEY_WAITS_FOR_ANSWER = "waits_for_answer"
        // The notification's answer for every track it listed: ANSWER_AGAIN
        // or ANSWER_REMOVE.
        const val KEY_ANSWER_MISSING = "answer_missing"
        const val ANSWER_AGAIN = "again"
        const val ANSWER_REMOVE = "remove"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_SCANNING = "scanning"
        const val KEY_CHECKING = "checking"
        const val KEY_PLAN_TRACKS = "plan_tracks"
        const val KEY_PLAN_BYTES = "plan_bytes"
        const val KEY_PLAN_FREE = "plan_free"
        const val KEY_DOWNLOADED = "downloaded"
        const val KEY_DELETED = "deleted"
        const val KEY_FAILED = "failed"
        const val KEY_STILL_MISSING = "still_missing"
        const val KEY_GONE = "gone"

        /** The tracks deleted from the phone that wait for an answer: those
         * this run found missing and left alone ("ask"). One downloaded again
         * that still isn't there is pending on the server, which retries it,
         * and the result says how many. Overwritten every run (not merged),
         * so a batch already answered doesn't linger if this run found none. */
        suspend fun storeMissing(context: Context, result: SyncResult) {
            Prefs.setPendingMissingTracks(context, missingJson(result.missingTracks))
            // The tracks no longer on the server, as this run found them:
            // replaced, not merged, so one kept or deleted elsewhere goes.
            val gone = result.goneHeld.map { it to true } + result.goneNoCopy.map { it to false }
            val goneJson = JSONArray().apply {
                gone.forEach { (ref, copy) ->
                    put(JSONObject().put("track_id", ref.trackId).put("relative_path", ref.relativePath).put("copy", copy))
                }
            }
            Prefs.setPendingGoneTracks(context, if (gone.isEmpty()) null else goneJson.toString())
            // The music Trobar didn't put in the folder: the note's count,
            // and the offer when Settings has it on. Null when the folder
            // couldn't be read: the last findings stand.
            result.foreignFiles?.let { Prefs.recordOtherFiles(context, it) }
        }

        private fun missingJson(tracks: List<TrackRef>): String? = if (tracks.isEmpty()) null else JSONArray().apply {
            tracks.forEach {
                put(JSONObject().put("track_id", it.trackId).put("relative_path", it.relativePath)
                    .put("album", it.album).put("album_artist", it.albumArtist))
            }
        }.toString()

        /** Sync now found tracks deleted from the phone and stopped: they
         * are what the question lists, and the app opens it
         * ([Prefs.missingQuestion]). The other findings stay as the
         * last finished run left them. */
        suspend fun askAboutMissing(context: Context, missing: List<TrackRef>) {
            Prefs.setPendingMissingTracks(context, missingJson(missing))
            // The notification's buttons answer for the stored list: once it
            // is replaced, they would answer for tracks it never listed.
            cancelMissingNotice(context)
            Prefs.setMissingQuestion(context, Prefs.MISSING_FROM_SYNC_NOW)
        }


        /** What a run does with tracks missing on disk. Under "ask", Sync now
         * asks before it syncs ([SyncEngine.MISSING_ASK_FIRST]), unless the
         * person said Not now ([leaveMissing]): then they are left alone, as
         * a run on its own leaves them. The other two settings act alike in
         * every run. */
        /** The behaviour a run takes, read from its input data: Sync now asks
         * first under Ask me, unless Not now was said or the notification
         * already answered. */
        internal fun missingBehaviorFor(setting: String, input: Data): String {
            val leaveMissing = input.getBoolean(KEY_LEAVE_MISSING, false) || input.getString(KEY_ANSWER_MISSING) != null
            val isManual = input.getBoolean(KEY_IS_MANUAL, false)
            return if (isManual && setting == Prefs.MISSING_ASK && !leaveMissing) SyncEngine.MISSING_ASK_FIRST else setting
        }
        const val KEY_ERROR = "error"
        const val ERROR_LOCAL_NETWORK = "local_network"
        internal const val ATTENTION_CHANNEL_ID = "sync_attention"
        private const val LOCAL_NETWORK_NOTIFICATION_ID = 1002

        /** "Sync paused · tap to allow". The tap opens Android's dialog over
         * the screen with the banner; the notice stays until the permission
         * is granted, since nothing else reminds before the next run. */
        internal fun notifyLocalNetworkNeeded(context: Context) {
            val texts = AppLanguage.wrap(context)
            ensureAttentionChannel(context, texts)
            val open = Intent(context, MainActivity::class.java)
                .putExtra(LocalNetworkPause.EXTRA_ASK, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val tap = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notification = NotificationCompat.Builder(context, ATTENTION_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(texts.getString(R.string.local_network_paused_title))
                .setContentText(texts.getString(R.string.local_network_notification_text))
                .setContentIntent(tap)
                .setOnlyAlertOnce(true)
                .build()
            // Without the notification permission this shows nothing; the Home
            // banner still says it when the app is opened.
            try {
                NotificationManagerCompat.from(context).notify(LOCAL_NETWORK_NOTIFICATION_ID, notification)
            } catch (_: SecurityException) {
            }
        }

        internal fun cancelLocalNetworkNotice(context: Context) {
            NotificationManagerCompat.from(context).cancel(LOCAL_NETWORK_NOTIFICATION_ID)
        }

        /** "N tracks deleted from this phone", with Download again and Remove
         * from sync for all of them; the tap opens the question album by
         * album. Replaced by each run that finds some, gone once answered:
         * the tap leaves it, since going back from the question leaves the
         * tracks waiting, and nothing else reminds before the next run. */
        internal fun notifyMissing(context: Context, count: Int) {
            val texts = AppLanguage.wrap(context)
            ensureAttentionChannel(context, texts)
            val open = Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_ASK_MISSING, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            fun answer(which: String, code: Int) = PendingIntent.getBroadcast(
                context, code, Intent(context, MissingAnswerReceiver::class.java).setAction(which), flags,
            )
            val text = texts.getString(R.string.missing_notification_text)
            val notification = NotificationCompat.Builder(context, ATTENTION_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(texts.resources.getQuantityString(R.plurals.missing_notification_title, count, count))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(PendingIntent.getActivity(context, MISSING_NOTIFICATION_ID, open, flags))
                .addAction(0, texts.getString(R.string.missing_ask_again), answer(ANSWER_AGAIN, 1))
                .addAction(0, texts.getString(R.string.missing_ask_remove), answer(ANSWER_REMOVE, 2))
                .setOnlyAlertOnce(true)
                .build()
            // Without the notification permission this shows nothing; Sync
            // now asks on the screen when the app is opened.
            try {
                NotificationManagerCompat.from(context).notify(MISSING_NOTIFICATION_ID, notification)
            } catch (_: SecurityException) {
            }
        }

        internal fun cancelMissingNotice(context: Context) {
            NotificationManagerCompat.from(context).cancel(MISSING_NOTIFICATION_ID)
        }

        /** The notification's tap: open the app on the question. */
        const val EXTRA_ASK_MISSING = "org.missing_foss.trobar.ASK_MISSING"
        private const val MISSING_NOTIFICATION_ID = 1003

        internal fun ensureAttentionChannel(context: Context, texts: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(ATTENTION_CHANNEL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        ATTENTION_CHANNEL_ID, texts.getString(R.string.notification_channel_attention),
                        NotificationManager.IMPORTANCE_DEFAULT,
                    ),
                )
            }
        }

        private const val PROGRESS_MIN_INTERVAL_MS = 1_000L
        private const val NOTIFICATION_CHANNEL_ID = "sync_progress"
        private const val NOTIFICATION_ID = 1001

        private fun ensureNotificationChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(NOTIFICATION_CHANNEL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        NOTIFICATION_CHANNEL_ID, context.getString(R.string.notification_channel_name), NotificationManager.IMPORTANCE_LOW,
                    ),
                )
            }
        }

        /** The progress notification. Its text is in the app's language: on
         * API 26-32 the worker's application context does not carry the
         * in-app choice, so the strings come from AppLanguage.wrap(context). */
        internal fun buildNotification(
            context: Context, done: Int, total: Int, scanning: Boolean, plan: SyncPlan? = null, checking: Boolean = false,
        ): Notification {
            val texts = AppLanguage.wrap(context)
            ensureNotificationChannel(context)
            val builder = NotificationCompat.Builder(context, NOTIFICATION_CHANNEL_ID)
                .setContentTitle("Trobar")
                // Status-bar icons render as pure alpha silhouettes — use the
                // mono rosette cutout, not the full-colour launcher artwork.
                .setSmallIcon(R.drawable.ic_notification)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
            when {
                scanning -> builder.setContentText(texts.getString(R.string.recovery_scanning))
                    .setProgress(0, 0, true)
                // As in Settings: no sync is under way until the check is done.
                checking -> builder.setContentText(texts.getString(R.string.sync_checking_files))
                    .setProgress(0, 0, true)
                // Until the first track is in, what the run will do; then how far it is.
                plan != null && done == 0 -> builder.setContentText(syncPlanText(texts, plan)).setProgress(total, 0, false)
                total > 0 -> builder.setContentText(texts.getString(R.string.notification_sync_progress, done, total))
                    .setProgress(total, done, false)
                else -> builder.setContentText(texts.getString(R.string.sync_in_progress))
                    .setProgress(0, 0, true)
            }
            return builder.build()
        }

        private fun buildForegroundInfo(
            context: Context, done: Int, total: Int, scanning: Boolean = false, plan: SyncPlan? = null, checking: Boolean = false,
        ): ForegroundInfo =
            ForegroundInfo(
                NOTIFICATION_ID, buildNotification(context, done, total, scanning, plan, checking),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )

        internal fun networkTypeFor(mode: String): NetworkType = when (mode) {
            Prefs.NETWORK_ANY -> NetworkType.CONNECTED
            Prefs.NETWORK_WIFI_AND_MOBILE -> NetworkType.NOT_ROAMING
            else -> NetworkType.UNMETERED
        }

        /** Re-enqueues with UPDATE so changing the network (or #93's
         * charging/idle) setting in Settings actually takes effect on the
         * existing periodic work, not just on a fresh pairing (KEEP would
         * silently ignore it). */
        suspend fun schedulePeriodic(context: Context) {
            val mode = Prefs.networkMode(context).firstOrNull() ?: Prefs.NETWORK_WIFI_ONLY
            val requireChargingAndIdle = Prefs.requireChargingAndIdle(context).firstOrNull() ?: false
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(networkTypeFor(mode))
                // #93: both gated on the same opt-in preference, never
                // independently — the issue's own settled design treats
                // "charging + idle" as one "convenient" condition, not two.
                // Both are enforced by the OS itself (WorkManager/JobScheduler);
                // this job simply doesn't run until they hold, at no battery
                // cost from polling.
                .setRequiresCharging(requireChargingAndIdle)
                .setRequiresDeviceIdle(requireChargingAndIdle)
                .build()
            val request = PeriodicWorkRequestBuilder<SyncWorker>(PERIODIC_INTERVAL_HOURS, TimeUnit.HOURS)
                .setConstraints(constraints)
                .apply {
                    // A failed background sync (server down, say) is tried
                    // again after 15 minutes, then 30, 60…, not WorkManager's
                    // default 30 seconds; the next periodic run comes
                    // regardless. Not on an idle-mode job: WorkManager refuses
                    // backoff criteria there (it retries those when the
                    // device is next idle).
                    if (!requireChargingAndIdle) {
                        setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_BACKOFF_MINUTES, TimeUnit.MINUTES)
                    }
                }
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request,
            )
        }

        /** Unpair (or re-enroll): forget the pairing, and stop the scheduled
         * and any pending manual sync with it, so nothing keeps firing into
         * a refused token or a server this phone has left. */
        suspend fun unpair(context: Context) {
            val work = WorkManager.getInstance(context)
            work.cancelUniqueWork(PERIODIC_WORK_NAME)
            work.cancelUniqueWork(MANUAL_WORK_NAME)
            Prefs.clearPairing(context)
            cancelLocalNetworkNotice(context)
            OfflineAnswers.clear(context)
        }

        /** User explicitly tapped "sync now" — still respects the same
         * Wi-Fi/+Mobile/+Roaming preference as auto-sync (this
         * used to hardcode NetworkType.CONNECTED, so a manual tap could
         * burn cellular data even with auto-sync restricted to Wi-Fi-only —
         * one shared setting rather than a second independent one, decided
         * when picking up the issue), but still via WorkManager so it
         * survives screen-off. Suspend because reading the preference is —
         * call from a coroutine scope. */
        suspend fun triggerManualSync(context: Context, leaveMissing: Boolean = false) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                MANUAL_WORK_NAME, ExistingWorkPolicy.REPLACE, manualRequest(networkMode(context), leaveMissing).build(),
            )
        }

        /** The notification's answer: a sync that first tells the server
         * [answer] for every track the notification listed. */
        suspend fun answerFromNotification(context: Context, answer: String) {
            cancelMissingNotice(context)
            WorkManager.getInstance(context).enqueueUniqueWork(
                MANUAL_WORK_NAME, ExistingWorkPolicy.REPLACE,
                manualRequest(networkMode(context)).setInputData(workDataOf(KEY_IS_MANUAL to true, KEY_ANSWER_MISSING to answer)).build(),
            )
        }

        /** Before a run: the notification's Download again or Remove from
         * sync, when this run carries one, told to the server for every
         * track it listed, so a track to download again is downloaded in
         * this same run, which does not stop to ask again. Returns the
         * engine's behaviour for the tracks deleted from the phone; throws
         * [IOException] when the answer could not be told. */
        internal suspend fun answerThenMissingBehavior(context: Context, api: ApiClient, setting: String, input: Data): AnswerStep {
            val answer = input.getString(KEY_ANSWER_MISSING)
            val answered = if (answer != null) answerStoredMissing(context, api, again = answer == ANSWER_AGAIN) else null
            return AnswerStep(missingBehaviorFor(setting, input), answered)
        }

        /** Every stored track deleted from the phone, downloaded again or
         * removed from this phone's sync; the list goes once the server has
         * it. Returns what was told, or null: nothing stored, nothing to say. */
        internal suspend fun answerStoredMissing(context: Context, api: ApiClient, again: Boolean): AnsweredMissing? {
            val ids = parsePendingMissing(Prefs.pendingMissingTracks(context).firstOrNull()).map { it.trackId }
            if (ids.isEmpty()) return null
            if (again) api.resolveMissingTracks(redownload = ids, exclude = emptyList())
            else api.resolveMissingTracks(redownload = emptyList(), exclude = ids)
            Prefs.setPendingMissingTracks(context, null)
            return AnsweredMissing(again, ids)
        }


        /** The Sync via setting changed: the scheduled sync takes it, and so
         * does a manual sync still waiting to start, which otherwise keeps
         * the network it was enqueued with (a sync started on Wi-Fi only
         * went on waiting for Wi-Fi after the switch to Wi-Fi + mobile).
         * The waiting work is updated in place, under its own id: unlike
         * REPLACE, an update never cancels a sync that started meanwhile
         * (it applies to a next run, which a one-time sync does not have),
         * and leaves a finished one finished. */
        suspend fun networkSettingChanged(context: Context) {
            schedulePeriodic(context)
            val work = WorkManager.getInstance(context)
            val mode = networkMode(context)
            withContext(Dispatchers.IO) {
                val waiting = work.getWorkInfosForUniqueWork(MANUAL_WORK_NAME).get()
                    .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
                for (info in waiting) {
                    // Its Not now goes with it: WorkInfo has no input data, so it is a tag too.
                    work.updateWork(updatedRequest(info, mode)).get()
                }
            }
        }

        private suspend fun networkMode(context: Context): String =
            Prefs.networkMode(context).firstOrNull() ?: Prefs.NETWORK_WIFI_ONLY

        /** A waiting manual sync, under its own id, with the network [mode] now set. */
        internal fun updatedRequest(info: WorkInfo, mode: String): WorkRequest =
            manualRequest(mode, KEY_LEAVE_MISSING in info.tags).setId(info.id).build()

        internal fun manualRequest(mode: String, leaveMissing: Boolean = false) = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(networkTypeFor(mode)).build())
            .setInputData(workDataOf(KEY_IS_MANUAL to true, KEY_LEAVE_MISSING to leaveMissing))
            .apply { if (leaveMissing) addTag(KEY_LEAVE_MISSING) }
    }
}

/** What the notification's answer came to, once its run is over:
 * the title, and a second line only when some tracks did not come
 * back. Removed from sync is done once the server has it. */
internal fun answerDoneText(texts: Context, answered: AnsweredMissing, result: SyncResult): Pair<String, String?> {
    val res = texts.resources
    val n = answered.trackIds.size
    if (!answered.again) return res.getQuantityString(R.plurals.missing_removed_done, n, n) to null
    val back = answered.trackIds.count { it in result.downloadedIds }
    val left = n - back
    val title = if (back == 0) texts.getString(R.string.missing_again_none)
    else res.getQuantityString(R.plurals.missing_again_done, back, back)
    return title to (if (left > 0) res.getQuantityString(R.plurals.missing_again_left, left, left) else null)
}

/** The notification's answer as told to the server: every track it listed. */
internal data class AnsweredMissing(val again: Boolean, val trackIds: List<Long>)

/** A run's start: the behaviour for tracks deleted from the phone, and the
 * notification's answer when this run carried one. */
internal data class AnswerStep(val behavior: String, val answered: AnsweredMissing?)

data class WorkSyncResult(
    val downloaded: Int, val deleted: Int, val failed: Int, val error: String?, val stillMissing: Int = 0, val gone: Int = 0,
)

/** Stores what a run left alone. A run on its own under "ask" that
 * found tracks deleted from the phone asks through the notification;
 * until it is answered they are neither downloaded again nor removed.
 * Sync now asked on the screen instead, or was told Not now: the list
 * it stores replaces the one an earlier notification listed, so that
 * notification goes too. */
internal suspend fun keepMissing(context: Context, result: SyncResult, isManual: Boolean, answered: AnsweredMissing? = null) {
    SyncWorker.storeMissing(context, result)
    if (result.missingTracks.isEmpty() || isManual) SyncWorker.cancelMissingNotice(context)
    else SyncWorker.notifyMissing(context, result.missingTracks.size)
    // The notification's button started this run: say what it came to.
    answered?.let { notifyAnswerDone(context, it, result) }
}

internal const val RESULTS_CHANNEL_ID = "sync_results"

/** Confirmations of what a notification's button did: low importance, so
 * Android files them under Silent, and the person can turn them off without
 * losing the questions on the attention channel. */
internal fun resultsChannel(texts: Context) = NotificationChannel(
    RESULTS_CHANNEL_ID, texts.getString(R.string.notification_channel_results),
    NotificationManager.IMPORTANCE_LOW,
)

/** Registers the results channel unless the device already has it. [existing]
 * and [create] default to the notification manager; a test passes its own to
 * read the channel this registers, which the device can't show back once a
 * channel was deleted. */
internal fun ensureResultsChannel(
    context: Context,
    texts: Context,
    existing: (String) -> NotificationChannel? = { context.getSystemService(NotificationManager::class.java).getNotificationChannel(it) },
    create: (NotificationChannel) -> Unit = { context.getSystemService(NotificationManager::class.java).createNotificationChannel(it) },
) {
    if (existing(RESULTS_CHANNEL_ID) == null) create(resultsChannel(texts))
}

/** A short, silent notice of what the notification's button did, on its
 * own low-importance channel; the tap opens the app. */
internal fun notifyAnswerDone(context: Context, answered: AnsweredMissing, result: SyncResult) {
    val texts = AppLanguage.wrap(context)
    ensureResultsChannel(context, texts)
    val (title, text) = answerDoneText(texts, answered, result)
    val open = Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    val builder = NotificationCompat.Builder(context, RESULTS_CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(title)
        .setContentIntent(PendingIntent.getActivity(context, ANSWER_DONE_NOTIFICATION_ID, open,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        .setSilent(true)
        .setAutoCancel(true)
    text?.let { builder.setContentText(it) }
    // Without the notification permission this shows nothing; Sync
    // shows the run's result when the app is opened.
    try {
        NotificationManagerCompat.from(context).notify(ANSWER_DONE_NOTIFICATION_ID, builder.build())
    } catch (_: SecurityException) {
    }
}
private const val ANSWER_DONE_NOTIFICATION_ID = 1004

fun Data.toSyncResult(): WorkSyncResult = WorkSyncResult(
    downloaded = getInt(SyncWorker.KEY_DOWNLOADED, 0),
    deleted = getInt(SyncWorker.KEY_DELETED, 0),
    failed = getInt(SyncWorker.KEY_FAILED, 0),
    error = getString(SyncWorker.KEY_ERROR),
    stillMissing = getInt(SyncWorker.KEY_STILL_MISSING, 0),
    gone = getInt(SyncWorker.KEY_GONE, 0),
)

/** Promotes the sync to a foreground service, unless Android refuses it.
 * From API 31 a job started from a restricted standby bucket may not start
 * one (ForegroundServiceStartNotAllowedException, an IllegalStateException).
 * The sync then carries on un-promoted, and isn't asked again: a throw out of
 * doWork() would fail the run without recording its result. */
internal class ForegroundPromoter(private val setForeground: suspend (ForegroundInfo) -> Unit) {
    @Volatile var refused = false
        private set

    suspend fun promote(info: ForegroundInfo) {
        if (refused) return
        try {
            setForeground(info)
        } catch (e: IllegalStateException) {
            Log.w("SyncWorker", "foreground promotion refused; syncing un-promoted", e)
            refused = true
        }
    }
}

/** Whether a progress update is worth posting: at most one per interval,
 * except the first, a switch between scanning, checking and downloading,
 * and the last track, which always go through. Called from parallel
 * downloads. */
internal class ProgressThrottle(private val minIntervalMs: Long) {
    private var lastAt: Long? = null
    private var lastPhase: Pair<Boolean, Boolean>? = null

    @Synchronized
    fun due(done: Int, total: Int, scanning: Boolean, nowMs: Long, checking: Boolean = false): Boolean {
        val last = lastAt
        val phase = scanning to checking
        val due = last == null || phase != lastPhase || (total > 0 && done >= total) ||
            nowMs - last >= minIntervalMs
        if (due) {
            lastAt = nowMs
            lastPhase = phase
        }
        return due
    }
}
