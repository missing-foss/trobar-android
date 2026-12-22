// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.rules.ActivityScenarioRule

/*
 * The compose rules every test uses: the v2 rules, which run composition on
 * a StandardTestDispatcher. Without one, the test environment resumed an effect on
 * whatever thread emitted to it: a StateFlow or DataStore write on an IO
 * worker ran a composition there, and now and then a measure pass beside
 * the main thread's own frame ("performMeasureAndLayout called during
 * measure layout", or a damaged slot table). A standard test dispatcher
 * queues those resumptions for the test environment to run instead.
 */

fun composeRule(): ComposeContentTestRule = createComposeRule()

inline fun <reified A : ComponentActivity> androidComposeRule(): AndroidComposeTestRule<ActivityScenarioRule<A>, A> =
    createAndroidComposeRule<A>()
