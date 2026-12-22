// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When another app's playback counts as a play, and "Music only". Made-up items only. */
class ScrobbleRuleTest {
    private fun song(durationMs: Long? = 200_000, type: Long? = null, genre: String? = null) =
        SessionItem("Aurelio Benedetti", "Cantabile", "Piano Diaries", durationMs, type, genre)

    // Music only

    @Test
    fun theDeclaredTypeDecidesFirst() {
        assertTrue(ScrobbleRule.isMusic(song(type = 1)))
        for (spoken in listOf(2L, 3L, 4L, 5L, 15L, 16L)) assertFalse("type $spoken", ScrobbleRule.isMusic(song(type = spoken)))
        // A music type wins over a spoken genre, and a podcast type over a music genre.
        assertTrue(ScrobbleRule.isMusic(song(type = 1, genre = "Podcast")))
        assertFalse(ScrobbleRule.isMusic(song(type = 3, genre = "Folk")))
    }

    @Test
    fun withoutATypeTheGenreDecides() {
        for (g in listOf("Podcast", "audiobook", "Spoken Word", " PODCASTS ")) assertFalse(g, ScrobbleRule.isMusic(song(genre = g)))
        assertTrue(ScrobbleRule.isMusic(song(genre = "Ambient")))
        // Mixed (0) says nothing, so the genre still decides.
        assertFalse(ScrobbleRule.isMusic(song(type = 0, genre = "Audiobook")))
    }

    @Test
    fun mixedSaysNothingSoItCountsUnlessTheGenreIsSpoken() {
        assertTrue(ScrobbleRule.isMusic(song(type = 0)))
        assertFalse(ScrobbleRule.isMusic(song(type = 0, genre = "Podcast")))
    }

    @Test
    fun whenNothingIsKnownItCountsHoweverLong() {
        assertTrue(ScrobbleRule.isMusic(song(durationMs = 40 * 60_000L)))
        assertTrue(ScrobbleRule.isMusic(song(genre = "")))
    }

    // How long is enough

    @Test
    fun theChosenShareOfTheLengthWithNoCap() {
        assertEquals(140_000L, ScrobbleRule.needed(200_000)) // 70 % by default
        for ((percent, ms) in listOf(50 to 100_000L, 60 to 120_000L, 70 to 140_000L, 80 to 160_000L, 90 to 180_000L)) {
            assertEquals("$percent %", ms, ScrobbleRule.needed(200_000, percent))
        }
        // No 4-minute cap: a long track needs its share too.
        assertEquals(1_050_000L, ScrobbleRule.needed(25 * 60_000L))
        assertEquals(1_350_000L, ScrobbleRule.needed(25 * 60_000L, 90))
    }

    @Test
    fun theThirtySecondFloorAndNoLength() {
        assertEquals(21_000L, ScrobbleRule.needed(30_000))
        assertNull(ScrobbleRule.needed(29_999))
        assertNull(ScrobbleRule.needed(29_999, 50))
        for (percent in ScrobbleRule.PERCENTS) {
            assertEquals(240_000L, ScrobbleRule.needed(null, percent))
            assertEquals(240_000L, ScrobbleRule.needed(0, percent))
            assertEquals(240_000L, ScrobbleRule.needed(-1, percent))
        }
    }

    @Test
    fun aShareNotOnOfferReadsAsTheDefault() {
        assertEquals(listOf(50, 60, 70, 80, 90), ScrobbleRule.PERCENTS)
        for (odd in listOf(null, 0, 49, 55, 100, 150, -70)) assertEquals("$odd", 70, ScrobbleRule.validPercent(odd))
        assertEquals(140_000L, ScrobbleRule.needed(200_000, 100))
        assertEquals(140_000L, ScrobbleRule.needed(200_000, 0))
    }

    // The tracker

    private var clock = 1_000_000_000_000L
    private var musicOnly = true

    // The tracker's own tests below run at 50 %, so their numbers stay round.
    private var percent = 50
    private fun tracker() = PlayTracker("Auxio", { musicOnly }, { clock }, percent = { percent })

    @Test
    fun aTrackerCountsAtSeventyPercentByDefault() {
        val t = PlayTracker("Auxio", { true }, { clock })
        t.onItem(song(), playing = true)
        clock += 139_000
        assertNull(t.tick())
        clock += 1_000
        assertNotNull(t.tick())
    }

    @Test
    fun theTrackerReadsTheShareOnEveryCheck() {
        percent = 90
        val t = tracker()
        t.onItem(song(), playing = true)
        clock += 150_000
        assertNull(t.tick())
        percent = 70 // changed while the item plays: the next check uses it
        assertNotNull(t.tick())
    }

    @Test
    fun aLongTrackIsNotCutShortAtFourMinutes() {
        percent = 70
        val t = tracker()
        t.onItem(song(durationMs = 10 * 60_000L), playing = true)
        clock += 4 * 60_000L
        assertNull(t.tick())
        clock += 3 * 60_000L - 1
        assertNull(t.tick())
        clock += 1
        assertNotNull(t.tick())
    }

    @Test
    fun itCountsOnceHalfHasPlayedAndOnlyOnce() {
        val t = tracker()
        t.onItem(song(), playing = true)
        clock += 99_000
        assertNull(t.tick())
        clock += 1_000
        val play = t.tick()
        assertNotNull(play)
        assertEquals(OtherAppPlay("Aurelio Benedetti", "Cantabile", "Piano Diaries", "Auxio", 1_000_000_000L), play)
        clock += 100_000
        assertNull(t.tick())
    }

    @Test
    fun pausedTimeDoesNotCount() {
        val t = tracker()
        t.onItem(song(), playing = true)
        clock += 60_000
        t.onPlaying(false)
        clock += 600_000
        assertNull(t.tick())
        t.onPlaying(true)
        clock += 39_000
        assertNull(t.tick())
        clock += 1_000
        assertNotNull(t.tick())
    }

    @Test
    fun aNewItemStartsOverAndTheSameItemDoesNot() {
        val t = tracker()
        t.onItem(song(), playing = true)
        clock += 90_000
        t.onItem(song(), playing = true) // the same item again: a metadata refresh
        clock += 10_000
        assertNotNull(t.tick())
        t.onItem(song().copy(title = "Nocturne"), playing = true)
        clock += 99_000
        assertNull(t.tick())
    }

    @Test
    fun backAtTheStartAfterItCountedIsAnotherPlay() {
        val t = tracker()
        t.onItem(song(), playing = true)
        clock += 200_000
        assertNotNull(t.tick())
        t.onPosition(1_000, playing = true) // on repeat
        clock += 100_000
        assertEquals(1_000_000_200L, t.tick()?.playedAt)
        // Near the start before it counted is not a restart.
        val u = tracker()
        u.onItem(song(), playing = true)
        u.onPosition(1_000, playing = true)
        clock += 100_000
        assertNotNull(u.tick())
    }

    @Test
    fun musicOnlySkipsSpokenItemsAndOffCountsThem() {
        val t = tracker()
        t.onItem(song(type = 3), playing = true)
        clock += 300_000
        assertNull(t.tick())
        musicOnly = false
        assertNotNull(t.tick())
    }

    @Test
    fun tooShortNeverCounts() {
        val t = tracker()
        t.onItem(song(durationMs = 20_000), playing = true)
        clock += 600_000
        assertNull(t.tick())
    }

    // The listener's settings reach its trackers

    @Test
    fun theStoredShareReachesTheListenersTrackers() {
        val storedShare = MutableStateFlow(90)
        val storedMusicOnly = MutableStateFlow(true)
        val scope = CoroutineScope(Dispatchers.Unconfined)
        try {
            val settings = TrackerSettings { clock }
            settings.follow(scope, storedMusicOnly, storedShare)
            val t = settings.tracker("Auxio")
            t.onItem(song(), playing = true)
            clock += 150_000 // 75 % of the item
            assertNull("90 % stored: 75 % is not enough", t.tick())
            storedShare.value = 70
            assertNotNull("70 % stored: 75 % counts", t.tick())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun theStoredMusicOnlyReachesTheListenersTrackers() {
        val storedMusicOnly = MutableStateFlow(true)
        val scope = CoroutineScope(Dispatchers.Unconfined)
        try {
            val settings = TrackerSettings { clock }
            settings.follow(scope, storedMusicOnly, MutableStateFlow(70))
            val t = settings.tracker("Auxio")
            t.onItem(song(genre = "Podcast"), playing = true)
            clock += 150_000
            assertNull("Music only: a podcast does not count", t.tick())
            storedMusicOnly.value = false
            assertNotNull("Music only off: it counts", t.tick())
        } finally {
            scope.cancel()
        }
    }
}
