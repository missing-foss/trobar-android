// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NoticesTextTest {
    private val sample = """
        <!--
        SPDX-License-Identifier: GPL-3.0-or-later
        -->

        # Third-party notices

        The app includes the components below, each under
        its own license.

        ---

        - **Coil** — Copyright (C) Coil Contributors. Loads
          album covers.
        - **OkHttp** (`com.squareup.okhttp3`) — see [Apache](#apache) below.

        | Glyphs | Source |
        |--------|--------|
        | Roon, Plex | [Simple Icons](https://simpleicons.org) |

        ## Apache

        ```
           1. Definitions.

              "License" shall mean the terms
              and conditions.
        -----
        ```
    """.trimIndent()

    @Test
    fun eachConstructBecomesPlainText() {
        assertEquals(
            listOf(
                NoticeBlock("Third-party notices", heading = true),
                NoticeBlock("The app includes the components below, each under its own license."),
                NoticeBlock("• Coil — Copyright (C) Coil Contributors. Loads album covers."),
                NoticeBlock("• OkHttp (com.squareup.okhttp3) — see Apache below."),
                NoticeBlock("Glyphs: Roon, Plex; Source: Simple Icons (https://simpleicons.org)"),
                NoticeBlock("Apache", heading = true),
                NoticeBlock("1. Definitions."),
                NoticeBlock("\"License\" shall mean the terms and conditions."),
            ),
            noticesAsText(sample),
        )
    }

    @Test
    fun theDialogLeavesOutTheFilesTitleAndBoldsTheOtherHeadings() {
        val shown = noticesAnnotated(noticesAsText(sample))
        assertTrue(shown.text, shown.text.startsWith("The app includes"))
        val bold = shown.spanStyles.map { shown.text.substring(it.start, it.end) }
        assertEquals(listOf("Apache"), bold)
    }

    @Test
    fun aFencedBlockKeepsItsCharactersWordForWord() {
        val blocks = noticesAsText("```\nSee **this** and [that](x) as `is`\n```")
        assertEquals(listOf(NoticeBlock("See **this** and [that](x) as `is`")), blocks)
    }

    /** The file the dialog shows: no Markdown is left to read, and it lists
     * only what the app includes. */
    @Test
    fun theShippedNoticesReadAsText() {
        val markdown = File("src/main/assets/THIRD_PARTY_NOTICES.md").readText()
        val blocks = noticesAsText(markdown)
        for (block in blocks) {
            for (syntax in listOf("<!--", "SPDX", "```", "](", "|", "**", "`")) {
                assertFalse("'$syntax' in: ${block.text}", block.text.contains(syntax))
            }
            assertFalse("starts with '#': ${block.text}", block.text.startsWith("#"))
        }
        val all = blocks.joinToString("\n") { it.text }
        for (notInTheApp in listOf("Flask", "Python", "Tailwind", "Alpine", "qrcode", "app/static")) {
            assertFalse("lists $notInTheApp", all.contains(notInTheApp))
        }
        for (inTheApp in listOf("OkHttp", "Okio", "Kotlin", "Protocol Buffers", "Fredoka", "Lucide")) {
            assertTrue("misses $inTheApp", all.contains(inTheApp))
        }
    }
}
