// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.content.ComponentName
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The listener only follows media sessions, so it turns off every kind of
 * notification. Android then shows all four categories unticked and locked
 * on its notification access page (measured on API 34 and 37), instead of
 * offering them ticked.
 */
@RunWith(AndroidJUnit4::class)
class ScrobbleListenerFiltersTest {
    @Test
    fun theListenerTurnsOffEveryKindOfNotification() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val info = context.packageManager.getServiceInfo(
            ComponentName(context, ScrobbleListenerService::class.java),
            PackageManager.GET_META_DATA,
        )
        val declared = info.metaData
            ?.getString(NotificationListenerService.META_DATA_DISABLED_FILTER_TYPES)
            .orEmpty()
            .split('|')
            .map { it.trim() }
            .toSet()
        assertEquals(setOf("conversations", "alerting", "ongoing", "silent"), declared)
    }
}
