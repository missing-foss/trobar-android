// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.res.Configuration
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue

/** The notification of a sync on its own that found tracks deleted from the
 * phone: its title, its two answers for every track, and what they start. */
@RunWith(AndroidJUnit4::class)
class MissingNoticeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val answers = ConcurrentLinkedQueue<String>()
    private val realAnswer = MissingAnswerReceiver.answerWith

    @Before
    fun setUp() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        MissingAnswerReceiver.answerWith = { _, answer -> answers.add(answer) }
        SyncWorker.cancelMissingNotice(context)
        manager.cancel(ANSWER_DONE_ID)
    }

    @After
    fun tearDown() {
        MissingAnswerReceiver.answerWith = realAnswer
        SyncWorker.cancelMissingNotice(context)
        manager.cancel(ANSWER_DONE_ID)
        runBlocking {
            Prefs.setPendingMissingTracks(context, null)
            Prefs.setMissingQuestion(context, null)
        }
    }

    private fun tracks(vararg ids: Long) = ids.map { TrackRef(it, "Artist/Album/0$it Song.flac", 1000) }

    private val manager = context.getSystemService(NotificationManager::class.java)

    private fun notice(): Notification? =
        manager.activeNotifications.firstOrNull { it.id == 1003 }?.notification

    private fun answerDone(): Notification? {
        val until = System.currentTimeMillis() + 5_000
        var n: Notification? = null
        while (n == null && System.currentTimeMillis() < until) {
            n = manager.activeNotifications.firstOrNull { it.id == ANSWER_DONE_ID }?.notification
            if (n == null) Thread.sleep(50)
        }
        return n
    }

    /** Posting and cancelling reach the system's list a moment later. */
    private fun noticeSettles(present: Boolean): Notification? {
        val until = System.currentTimeMillis() + 5_000
        while ((notice() != null) != present && System.currentTimeMillis() < until) Thread.sleep(50)
        return notice()
    }

    @Test
    fun itSaysHowManyAndOffersBothAnswers() {
        SyncWorker.notifyMissing(context, 13)
        val n = noticeSettles(present = true)!!
        assertEquals("13 tracks deleted from this phone", n.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(listOf("Download again", "Remove from sync"), n.actions.map { it.title.toString() })
        assertNotNull("the tap opens the question", n.contentIntent)
    }

    /** Android removes an auto-cancel notification when it is tapped. The
     * tap only opens the question, and going back leaves it unanswered, so
     * the notification must stay until an answer takes it away. */
    @Test
    fun theTapLeavesTheNotificationUntilTheQuestionIsAnswered() {
        SyncWorker.notifyMissing(context, 2)
        val n = noticeSettles(present = true)!!
        assertEquals("not removed by the tap", 0, n.flags and Notification.FLAG_AUTO_CANCEL)
    }

    @Test
    fun eachButtonStartsTheSyncWithItsAnswer() {
        SyncWorker.notifyMissing(context, 2)
        val n = noticeSettles(present = true)!!
        n.actions[1].actionIntent.send()
        val until = System.currentTimeMillis() + 5_000
        while (answers.isEmpty() && System.currentTimeMillis() < until) Thread.sleep(50)
        n.actions[0].actionIntent.send()
        while (answers.size < 2 && System.currentTimeMillis() < until) Thread.sleep(50)
        assertEquals(listOf(SyncWorker.ANSWER_REMOVE, SyncWorker.ANSWER_AGAIN), answers.toList())
    }

    /** A run on its own asked about X and Y; X, Y and Z were then stored by
     * Sync now. The notification's buttons answer for the stored list, so
     * it must not stay to answer for Z, which it never listed. */
    @Test
    fun syncNowAskingAgainTakesTheNotificationAway() {
        runBlocking { keepMissing(context, SyncResult(0, 0, 0, missingTracks = tracks(1, 2)), isManual = false) }
        assertEquals("2 tracks deleted from this phone",
            noticeSettles(present = true)!!.extras.getString(Notification.EXTRA_TITLE))
        runBlocking { SyncWorker.askAboutMissing(context, tracks(1, 2, 3)) }
        assertNull("no notification left to answer for track 3", noticeSettles(present = false))
    }

    @Test
    fun notNowStoringALongerListTakesTheNotificationAway() {
        runBlocking { keepMissing(context, SyncResult(0, 0, 0, missingTracks = tracks(1, 2)), isManual = false) }
        noticeSettles(present = true)!!
        runBlocking { keepMissing(context, SyncResult(0, 0, 0, missingTracks = tracks(1, 2, 3)), isManual = true) }
        assertNull("no notification left to answer for track 3", noticeSettles(present = false))
    }

    /** A later run on its own lists what it stored, and says the new count. */
    @Test
    fun aRunOnItsOwnSaysTheCountOfTheListItStores() {
        runBlocking { keepMissing(context, SyncResult(0, 0, 0, missingTracks = tracks(1, 2)), isManual = false) }
        noticeSettles(present = true)!!
        runBlocking { keepMissing(context, SyncResult(0, 0, 0, missingTracks = tracks(1, 2, 3)), isManual = false) }
        val until = System.currentTimeMillis() + 5_000
        while (notice()?.extras?.getString(Notification.EXTRA_TITLE) != "3 tracks deleted from this phone" &&
            System.currentTimeMillis() < until) Thread.sleep(50)
        assertEquals("3 tracks deleted from this phone", notice()?.extras?.getString(Notification.EXTRA_TITLE))
    }

    /** After the notification's Download again: how many came back, said
     * once the run is over, without a sound. */
    @Test
    fun downloadAgainSaysHowManyCameBackSilently() {
        notifyAnswerDone(context, AnsweredMissing(again = true, trackIds = listOf(1, 2, 3)),
            SyncResult(3, 0, 0, downloadedIds = setOf(1, 2, 3)))
        val n = answerDone()!!
        assertEquals("3 tracks downloaded again", n.extras.getString(Notification.EXTRA_TITLE))
        assertNull("nothing left out, no second line", n.extras.getCharSequence(Notification.EXTRA_TEXT))
        // NotificationCompat's silent on API 26+: in a group whose alerts go
        // to the summary only, so this one never sounds (the default is all).
        assertEquals(Notification.GROUP_ALERT_SUMMARY, n.groupAlertBehavior)
        assertNotNull("the tap opens the app", n.contentIntent)
        // Its own channel, low importance: filed under Silent, and turned
        // off apart from the questions.
        assertEquals("sync_results", n.channelId)
        // Read from the channel the code registers, not from the device: one
        // already there keeps its settings, and a deleted one comes back with them.
        val registered = mutableListOf<NotificationChannel>()
        ensureResultsChannel(context, context, existing = { null }, create = { registered += it })
        val channel = registered.single()
        assertEquals("sync_results", channel.id)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
        assertEquals("Sync results", channel.name.toString())
        // Unlike the question's notice, which stays until it is answered.
        assertTrue("the tap also takes it away", n.flags and Notification.FLAG_AUTO_CANCEL != 0)
    }

    /** Only the listed tracks this run downloaded count; the others are said apart. */
    @Test
    fun downloadAgainSaysHowManyDidNotComeBack() {
        notifyAnswerDone(context, AnsweredMissing(again = true, trackIds = listOf(1, 2, 3)),
            SyncResult(2, 0, 2, downloadedIds = setOf(1, 9)))
        val n = answerDone()!!
        assertEquals("1 track downloaded again", n.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("2 tracks could not be downloaded again", n.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
    }

    /** The run the button started keeps what it left and then says what
     * the answer came to; a run without an answer posts nothing of the kind. */
    @Test
    fun theAnswersRunPostsItsConfirmation() {
        runBlocking { keepMissing(context, SyncResult(0, 0, 0), isManual = true) }
        Thread.sleep(500)
        assertNull("no answer, no confirmation", manager.activeNotifications.firstOrNull { it.id == ANSWER_DONE_ID })
        runBlocking {
            keepMissing(context, SyncResult(0, 0, 0), isManual = true,
                answered = AnsweredMissing(again = false, trackIds = listOf(1, 2, 3)))
        }
        assertEquals("3 tracks removed from this phone's sync", answerDone()?.extras?.getString(Notification.EXTRA_TITLE))
    }

    @Test
    fun aRunThatStoppedSaysNoneCameBack() {
        val (title, text) = answerDoneText(context, AnsweredMissing(again = true, trackIds = listOf(1, 2)),
            SyncResult(0, 0, 0, error = "Server unreachable"))
        assertEquals("No track downloaded again", title)
        assertEquals("2 tracks could not be downloaded again", text)
    }

    @Test
    fun removeFromSyncSaysHowManyLeftTheSync() {
        notifyAnswerDone(context, AnsweredMissing(again = false, trackIds = listOf(1, 2)), SyncResult(0, 0, 0))
        val n = answerDone()!!
        assertEquals("2 tracks removed from this phone's sync", n.extras.getString(Notification.EXTRA_TITLE))
        assertNull(n.extras.getCharSequence(Notification.EXTRA_TEXT))
    }

    @Test
    fun inFrenchTheConfirmationsCountTitres() {
        val config = Configuration(context.resources.configuration).apply { setLocale(Locale.FRENCH) }
        val fr = context.createConfigurationContext(config)
        val again = AnsweredMissing(again = true, trackIds = (1L..20L).toList())
        assertEquals("20 titres retéléchargés" to null,
            answerDoneText(fr, again, SyncResult(20, 0, 0, downloadedIds = (1L..20L).toSet())))
        assertEquals("1 titre retéléchargé" to "19 titres n'ont pas pu être retéléchargés",
            answerDoneText(fr, again, SyncResult(1, 0, 19, downloadedIds = setOf(1L))))
        assertEquals("Aucun titre retéléchargé" to "1 titre n'a pas pu être retéléchargé",
            answerDoneText(fr, AnsweredMissing(again = true, trackIds = listOf(1)), SyncResult(0, 0, 1)))
        assertEquals("1 titre retiré de la synchro de ce téléphone" to null,
            answerDoneText(fr, AnsweredMissing(again = false, trackIds = listOf(1)), SyncResult(0, 0, 0)))
    }

    private companion object {
        const val ANSWER_DONE_ID = 1004
    }
}
