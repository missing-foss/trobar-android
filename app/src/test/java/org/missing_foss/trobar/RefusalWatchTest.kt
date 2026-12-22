// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later

package org.missing_foss.trobar

import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** What Android 17 was measured to do: a dialog it shows pauses the
 * activity; a refusal it gives without one does not. */
class RefusalWatchTest {
    private lateinit var lifecycle: LifecycleRegistry
    private lateinit var watch: RefusalWatch

    /** Records each request instead of asking Android. */
    private val launcher = object : ActivityResultLauncher<String>() {
        val asked = mutableListOf<String>()
        override val contract: ActivityResultContract<String, *> = ActivityResultContracts.RequestPermission()
        override fun launch(input: String, options: ActivityOptionsCompat?) {
            asked += input
        }
        override fun unregister() = Unit
    }

    @Before
    fun setUp() {
        val owner = object : LifecycleOwner {
            override val lifecycle: Lifecycle get() = this@RefusalWatchTest.lifecycle
        }
        lifecycle = LifecycleRegistry.createUnsafe(owner)
        lifecycle.currentState = Lifecycle.State.RESUMED
        watch = RefusalWatch(lifecycle)
    }

    private fun dialogShownAndClosed() {
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    @Test
    fun theRequestGoesOut() {
        watch.launch(launcher, PERMISSION)
        assertEquals(listOf(PERMISSION), launcher.asked)
    }

    @Test
    fun aRefusalWithNoDialogIsSilent() {
        watch.launch(launcher, PERMISSION)
        assertTrue(watch.refusedWithoutAsking(granted = false))
    }

    @Test
    fun aRefusalGivenInTheDialogIsNot() {
        // Don't allow, and Back on the first dialog, alike.
        watch.launch(launcher, PERMISSION)
        dialogShownAndClosed()
        assertFalse(watch.refusedWithoutAsking(granted = false))
    }

    @Test
    fun aGrantIsNeverARefusal() {
        watch.launch(launcher, PERMISSION)
        assertFalse(watch.refusedWithoutAsking(granted = true))
    }

    @Test
    fun aPauseBeforeTheRequestDoesNotCount() {
        dialogShownAndClosed()
        watch.launch(launcher, PERMISSION)
        assertTrue(watch.refusedWithoutAsking(granted = false))
    }

    @Test
    fun theLastRequestsDialogDoesNotCountForTheNext() {
        watch.launch(launcher, PERMISSION)
        dialogShownAndClosed()
        watch.refusedWithoutAsking(granted = false)
        watch.launch(launcher, PERMISSION)
        assertTrue(watch.refusedWithoutAsking(granted = false))
    }

    @Test
    fun anAnswerToNoRequestOfThisWatchIsNeverSilent() {
        // The activity was recreated while the dialog was up.
        assertFalse(watch.refusedWithoutAsking(granted = false))
    }

    @Test
    fun aClosedWatchStopsListening() {
        watch.close()
        watch.launch(launcher, PERMISSION)
        dialogShownAndClosed()
        assertTrue(watch.refusedWithoutAsking(granted = false))
    }

    private companion object {
        const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
