// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later

package org.missing_foss.trobar

import androidx.activity.result.ActivityResultLauncher
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/**
 * Tells a refusal Android gives on its own from one given in its dialog.
 *
 * Once a permission has been refused twice, Android stops showing the dialog
 * and refuses at once; only Android's settings can grant it then. A dialog
 * that is shown pauses the activity, and a refusal without one comes back
 * without a pause. The rationale flag can't tell them apart: it also reads
 * false after the first dialog is dismissed with Back, and after the second
 * explicit refusal, both of which the person answered themselves.
 *
 * Requests go out through [launch], so none can be made without the watch
 * knowing. An answer to no request of this watch (the activity was recreated
 * while the dialog was up) is never taken for a silent refusal.
 */
internal class RefusalWatch(private val lifecycle: Lifecycle) {
    private var asking = false
    private var paused = false
    private val observer = LifecycleEventObserver { _, event ->
        if (asking && event == Lifecycle.Event.ON_PAUSE) paused = true
    }

    init {
        lifecycle.addObserver(observer)
    }

    /** Makes the request, noted as this watch's own. */
    fun <I> launch(launcher: ActivityResultLauncher<I>, input: I) {
        asking = true
        paused = false
        launcher.launch(input)
    }

    /** The answer came: true when it is a refusal no dialog was shown for. */
    fun refusedWithoutAsking(granted: Boolean): Boolean {
        val silent = asking && !granted && !paused
        asking = false
        return silent
    }

    fun close() = lifecycle.removeObserver(observer)
}

/** A [RefusalWatch] on the composition's lifecycle, removed with it. */
@Composable
internal fun rememberRefusalWatch(): RefusalWatch {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val watch = remember(lifecycle) { RefusalWatch(lifecycle) }
    DisposableEffect(watch) { onDispose { watch.close() } }
    return watch
}
