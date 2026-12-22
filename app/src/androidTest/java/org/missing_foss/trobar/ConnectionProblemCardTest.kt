// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConnectionProblemCardTest {
    @get:Rule
    val compose = composeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun s(id: Int) = context.getString(id)

    private var retries = 0
    private var reEnrolls = 0

    private fun setCard(unauthorized: Boolean) {
        compose.setContent {
            MaterialTheme {
                ConnectionProblemCard(
                    unauthorized = unauthorized,
                    serverUrl = "https://music.example",
                    onRetry = { retries++ },
                    onReEnroll = { reEnrolls++ },
                    onServerUrlChanged = {},
                )
            }
        }
    }

    @Test
    fun unreachableIsOneLineWithRetry() {
        setCard(unauthorized = false)
        val card = compose.onNodeWithTag("connection_problem").getBoundsInRoot()
        val title = compose.onNodeWithText(s(R.string.conn_unreachable_title)).getBoundsInRoot()
        val retry = compose.onNodeWithText(s(R.string.conn_retry)).getBoundsInRoot()
        // Retry sits beside the title, not under it, and the card stays a row high.
        assertTrue("Retry starts below the title", retry.top < title.bottom)
        assertTrue("Retry is not after the title", retry.left >= title.right)
        assertTrue("card is ${card.bottom - card.top} high", card.bottom - card.top <= 64.dp)
        compose.onNodeWithText(s(R.string.conn_retry)).performClick()
        assertEquals(1, retries)
    }

    @Test
    fun theOtherTwoActionsFoldUnderTheMenu() {
        setCard(unauthorized = false)
        compose.onNodeWithText(s(R.string.conn_change_server)).assertDoesNotExist()
        compose.onNodeWithText(s(R.string.conn_re_pair)).assertDoesNotExist()

        compose.onNodeWithContentDescription(s(R.string.conn_more)).performClick()
        compose.onNodeWithText(s(R.string.conn_re_pair)).performClick()
        assertEquals(1, reEnrolls)

        compose.onNodeWithContentDescription(s(R.string.conn_more)).performClick()
        compose.onNodeWithText(s(R.string.conn_change_server)).performClick()
        compose.onNodeWithText(s(R.string.server_address_dialog_title)).assertIsDisplayed()
        assertEquals(0, retries)
    }

    @Test
    fun unrecognisedKeepsItsExplanationAndReEnroll() {
        setCard(unauthorized = true)
        compose.onNodeWithText(s(R.string.conn_unauthorized_body)).assertIsDisplayed()
        compose.onNodeWithText(s(R.string.conn_re_enroll)).performClick()
        assertEquals(1, reEnrolls)
        compose.onNodeWithContentDescription(s(R.string.conn_more)).assertDoesNotExist()
    }
}
