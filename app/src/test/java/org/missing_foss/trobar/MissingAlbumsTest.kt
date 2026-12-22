// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import org.junit.Assert.assertEquals
import org.junit.Test

class MissingAlbumsTest {
    @Test
    fun tracksAreGroupedByTheirFolderAndOrderedByArtistThenTitle() {
        val albums = missingAlbums(listOf(
            MissingTrackInfo(1, "bob Lenoir/Night Trains/01 - Platform.flac"),
            MissingTrackInfo(2, "Alice Martin/Low Tide/01 - Sand.flac"),
            MissingTrackInfo(3, "Alice Martin/harbour Lights/01 - Pier.flac"),
            MissingTrackInfo(4, "Alice Martin/harbour Lights/02 - Buoy.flac"),
        ))
        assertEquals(
            listOf(
                MissingAlbum("Alice Martin/harbour Lights", "harbour Lights", "Alice Martin", listOf(3, 4)),
                MissingAlbum("Alice Martin/Low Tide", "Low Tide", "Alice Martin", listOf(2)),
                MissingAlbum("bob Lenoir/Night Trains", "Night Trains", "bob Lenoir", listOf(1)),
            ),
            albums,
        )
    }

    @Test
    fun aFolderWithNoFolderAboveHasNoArtist() {
        assertEquals(
            listOf(MissingAlbum("Mixtape", "Mixtape", null, listOf(7))),
            missingAlbums(listOf(MissingTrackInfo(7, "Mixtape/01 - A.flac"))),
        )
    }

    @Test
    fun aFileAtTheTopOfTheSyncFolderIsItsOwnEntry() {
        assertEquals(
            listOf(MissingAlbum("loose.flac", "loose.flac", null, listOf(9))),
            missingAlbums(listOf(MissingTrackInfo(9, "loose.flac"))),
        )
    }

    // The library's names, sent by the server: a « : » in a title is a « - »
    // in its folder's name.
    @Test
    fun anAlbumTakesTheLibrarysTitleAndAlbumArtistOverItsFolder() {
        val albums = missingAlbums(listOf(
            MissingTrackInfo(1, "Alice Martin/Now 42 - Live/01 - One.flac", "Now 42: Live", "Alice Martin & Band"),
            MissingTrackInfo(2, "Alice Martin/Now 42 - Live/02 - Two.flac", "Now 42: Live", "Alice Martin & Band"),
        ))
        assertEquals(
            listOf(MissingAlbum("Alice Martin/Now 42 - Live", "Now 42: Live", "Alice Martin & Band", listOf(1, 2))),
            albums,
        )
    }

    @Test
    fun albumsAreOrderedByTheLibrarysNamesNotTheFolders() {
        val albums = missingAlbums(listOf(
            MissingTrackInfo(1, "Z/Folder/01.flac", "Night Trains", "bob Lenoir"),
            MissingTrackInfo(2, "A/Folder/01.flac", "Pier", "Zoé"),
        ))
        assertEquals(listOf("Night Trains", "Pier"), albums.map { it.title })
    }

    @Test
    fun anOlderServerLeavesTheFolderNames() {
        assertEquals(
            listOf(MissingAlbum("Alice Martin/Now 42 - Live", "Now 42 - Live", "Alice Martin", listOf(1))),
            missingAlbums(listOf(MissingTrackInfo(1, "Alice Martin/Now 42 - Live/01 - One.flac", null, null))),
        )
    }

    @Test
    fun aFolderWhoseTracksNameTwoAlbumsKeepsItsOwnName() {
        val albums = missingAlbums(listOf(
            MissingTrackInfo(1, "Alice Martin/Mix/01.flac", "Low Tide", "Alice Martin"),
            MissingTrackInfo(2, "Alice Martin/Mix/02.flac", "High Tide", "Alice Martin"),
        ))
        assertEquals(listOf(MissingAlbum("Alice Martin/Mix", "Mix", "Alice Martin", listOf(1, 2))), albums)
    }

    @Test
    fun oneTrackWithoutTheNameLeavesTheFolderName() {
        val albums = missingAlbums(listOf(
            MissingTrackInfo(1, "Alice Martin/Now 42 - Live/01.flac", "Now 42: Live", "Alice Martin"),
            MissingTrackInfo(2, "Alice Martin/Now 42 - Live/02.flac", null, "Alice Martin"),
        ))
        assertEquals(listOf("Now 42 - Live"), albums.map { it.title })
    }

    @Test
    fun aBlankAlbumOrArtistLeavesTheFolderNames() {
        assertEquals(
            listOf(MissingAlbum("bob Lenoir/Untitled", "Untitled", "bob Lenoir", listOf(5))),
            missingAlbums(listOf(MissingTrackInfo(5, "bob Lenoir/Untitled/01.flac", "", " "))),
        )
    }

    @Test
    fun theArtistComesFromTheLibraryEvenWhenTheTitleCannot() {
        val albums = missingAlbums(listOf(
            MissingTrackInfo(1, "Folder Artist/Mix/01.flac", "Low Tide", "Alice Martin"),
            MissingTrackInfo(2, "Folder Artist/Mix/02.flac", "High Tide", "Alice Martin"),
        ))
        assertEquals(listOf(MissingAlbum("Folder Artist/Mix", "Mix", "Alice Martin", listOf(1, 2))), albums)
    }
}
