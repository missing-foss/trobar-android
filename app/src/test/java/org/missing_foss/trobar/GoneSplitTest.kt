// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import org.junit.Assert.assertEquals
import org.junit.Test

/** Tracks no longer on the server, split by whether this phone holds a copy,
 * with the downloads that answered 404 among those without. */
class GoneSplitTest {
    private fun ref(id: Long, path: String) = TrackDeleteRef(id, path)

    @Test
    fun aCopyHereIsHeldAndNoneIsNot() {
        val (held, noCopy) = splitGone(
            listOf(ref(1, "A/1.flac"), ref(2, "A/2.flac")), emptyList(),
        ) { it == "A/1.flac" }
        assertEquals(listOf(ref(1, "A/1.flac")), held)
        assertEquals(listOf(ref(2, "A/2.flac")), noCopy)
    }

    @Test
    fun aDownloadThatGotA404IsAmongThoseWithNoCopy() {
        val (held, noCopy) = splitGone(emptyList(), listOf(ref(3, "B/3.flac"))) { true }
        assertEquals(emptyList<TrackDeleteRef>(), held)
        assertEquals(listOf(ref(3, "B/3.flac")), noCopy)
    }

    @Test
    fun aFolderThatCantBeReadCountsEveryCopyAsHeld() {
        // Its lookups find nothing; that must not read as "no copy here".
        val (held, noCopy) = splitGone(listOf(ref(1, "A/1.flac")), listOf(ref(3, "B/3.flac")), readable = false) { false }
        assertEquals(listOf(ref(1, "A/1.flac")), held)
        assertEquals(listOf(ref(3, "B/3.flac")), noCopy)
    }

    private fun gone(id: Long, path: String) = GoneTrackInfo(id, path, copy = true)

    @Test
    fun deleteOnAFolderThatCantBeReadDeletesAndTellsNothing() {
        var asked = 0
        val (toAck, left) = deleteHeldCopies(false, listOf(gone(1, "A/1.flac"), gone(2, "A/2.flac"))) { asked++; null }
        assertEquals(emptyList<GoneTrackInfo>(), toAck)
        assertEquals(listOf(gone(1, "A/1.flac"), gone(2, "A/2.flac")), left)
        assertEquals("no lookup at all", 0, asked)
    }

    @Test
    fun deleteTellsTheServerAboutWhatWentAndKeepsWhatCouldNotBeDeleted() {
        val results = mapOf("A/1.flac" to true, "A/2.flac" to false, "A/3.flac" to null)
        val (toAck, left) = deleteHeldCopies(true, listOf(gone(1, "A/1.flac"), gone(2, "A/2.flac"), gone(3, "A/3.flac"))) {
            results.getValue(it)
        }
        assertEquals(listOf(gone(1, "A/1.flac"), gone(3, "A/3.flac")), toAck) // deleted, or already gone
        assertEquals(listOf(gone(2, "A/2.flac")), left)
    }

    @Test
    fun aTrackIsInOneListOnly() {
        // Gone with a copy, and also a 404: it is held, not listed twice.
        val (held, noCopy) = splitGone(
            listOf(ref(1, "A/1.flac")), listOf(ref(1, "A/1.flac"), ref(4, "C/4.flac"), ref(4, "C/4.flac")),
        ) { true }
        assertEquals(listOf(ref(1, "A/1.flac")), held)
        assertEquals(listOf(ref(4, "C/4.flac")), noCopy)
    }
}
