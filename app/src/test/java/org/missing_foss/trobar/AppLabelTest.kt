// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import org.junit.Assert.assertEquals
import org.junit.Test

/** The name shown for an app seen playing: its label, the package name only as a last resort. */
class AppLabelTest {
    @Test
    fun theLabelWinsWhenAndroidGivesOne() {
        assertEquals("Example Browser", labelOrPackage("org.example.browser", "Example Browser"))
    }

    @Test
    fun anAppAndroidHidesFallsBackToItsPackageName() {
        assertEquals("org.example.browser", labelOrPackage("org.example.browser", null))
    }

    @Test
    fun aBlankLabelFallsBackToThePackageName() {
        assertEquals("org.example.browser", labelOrPackage("org.example.browser", "  "))
    }

    @Test
    fun aLabelIsShownWithoutSurroundingSpace() {
        assertEquals("Example Browser", labelOrPackage("org.example.browser", " Example Browser\n"))
    }
}
