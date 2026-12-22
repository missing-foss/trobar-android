// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/** The pairing wizard's card for a refused local-network permission: its two
 * buttons keep their labels whole, side by side or one under the other. */
@RunWith(AndroidJUnit4::class)
class LocalNetworkCardTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun setCard(widthDp: Int, fontScale: Float, french: Boolean) {
        compose.setContent {
            val base = LocalContext.current
            val config = Configuration(base.resources.configuration).apply { if (french) setLocale(Locale.FRENCH) }
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalContext provides base.createConfigurationContext(config),
                LocalConfiguration provides config,
                LocalDensity provides Density(density.density, fontScale),
            ) {
                MaterialTheme {
                    Box(Modifier.requiredWidth(widthDp.dp)) {
                        LocalNetworkCard(refused = true, onContinue = {}, onOpenSettings = {}, onTryAgain = {})
                    }
                }
            }
        }
        compose.onNodeWithTag("local_network_refused").assertExists()
    }

    private fun lineCount(text: String): Int {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        return layouts.single().lineCount
    }

    // "Réessayer" is one word: it must never be split. "Ouvrir les
    // réglages" may wrap between its words at a large text size.
    @Test
    fun inFrenchRetryStaysWholeAtALargerTextSize() {
        setCard(NARROWEST_PHONE_DP, LARGER_FONT_SCALE, french = true)
        assertEquals(1, lineCount("Réessayer"))
    }

    @Test
    fun inFrenchRetryStaysWholeAtTheLargestTextSize() {
        setCard(NARROWEST_PHONE_DP, LARGEST_FONT_SCALE, french = true)
        assertEquals(1, lineCount("Réessayer"))
    }

    @Test
    fun inFrenchAtTheDefaultSizeBothStayOnOneLine() {
        setCard(NARROWEST_PHONE_DP, 1f, french = true)
        assertEquals(1, lineCount("Réessayer"))
        assertEquals(1, lineCount("Ouvrir les réglages"))
    }

    @Test
    fun inEnglishTheyStillFit() {
        setCard(NARROWEST_PHONE_DP, 1f, french = false)
        assertEquals(1, lineCount(TRY_AGAIN_EN))
        assertEquals(1, lineCount(OPEN_SETTINGS_EN))
    }

    private companion object {
        const val NARROWEST_PHONE_DP = 320 // the smallest width Android's compatibility definition allows a phone
        const val LARGER_FONT_SCALE = 1.3f
        const val LARGEST_FONT_SCALE = 2f
        const val TRY_AGAIN_EN = "Try again"
        const val OPEN_SETTINGS_EN = "Open settings"
    }
}
