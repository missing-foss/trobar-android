// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
// The About screen's Licence dialog: the hard-wrapped licence file is shown
// as flowing paragraphs, so the dialog's own wrapping is the only one.

package org.missing_foss.trobar

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnwrapParagraphsTest {
    @Test
    fun linesOfAParagraphJoinAndBlankLinesStillSeparate() {
        val wrapped = "  The licenses for most software\nare designed to take away\n\n" +
            "    a) The work must carry\n    prominent notices.\n"
        assertEquals(
            "The licenses for most software are designed to take away\n\n" +
                "a) The work must carry prominent notices.",
            unwrapParagraphs(wrapped),
        )
    }

    @Test
    fun runsOfBlankLinesAndWindowsEndingsMakeOneBreak() {
        assertEquals("one two\n\nthree", unwrapParagraphs("\r\none\r\ntwo\r\n\r\n  \r\n\r\nthree\r\n\r\n"))
    }

    @Test
    fun theShippedLicenceKeepsEveryParagraphAndNoLineBreakInside() {
        val raw = File("src/main/assets/LICENSE").readText()
        val shown = unwrapParagraphs(raw).split("\n\n")
        val blocks = raw.split(Regex("\\n\\s*\\n")).filter { it.isNotBlank() }
        assertEquals(blocks.size, shown.size)
        assertTrue(shown.none { '\n' in it })
        assertTrue(
            "free software for all its users." in
                shown.single { it.startsWith("The licenses for most software") },
        )
        assertFalse(shown.any { it.startsWith(" ") || it.endsWith(" ") })
    }
}
