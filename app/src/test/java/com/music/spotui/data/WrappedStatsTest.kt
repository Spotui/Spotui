package com.music.spotui.data

import com.metrolist.spotify.models.SpotifyArtist
import com.metrolist.spotify.models.SpotifySimpleArtist
import com.metrolist.spotify.models.SpotifyTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WrappedStatsTest {
    private fun track(artistId: String, popularity: Int) =
        SpotifyTrack(id = "t$artistId$popularity", artists = listOf(SpotifySimpleArtist(id = artistId)), popularity = popularity)

    @Test
    fun topArtistsGenreOutweighsAGenreSharedFarDown() {
        val artists = listOf(
            SpotifyArtist(id = "a", genres = listOf("hip hop")),
            SpotifyArtist(id = "b", genres = listOf("pop")),
            SpotifyArtist(id = "c", genres = listOf("pop")),
            SpotifyArtist(id = "d", genres = listOf("indie rock")),
        )
        // hip hop: 4, pop: 3 + 2 = 5 → pop wins only because two artists share it
        val stats = WrappedStats.from(artists, emptyList())
        assertEquals("Pop", stats.topGenre)
        assertEquals(3, stats.genreCount)
        assertEquals("Hip Hop", WrappedStats.from(artists.take(2), emptyList()).topGenre)
    }

    @Test
    fun tracksGiveTasteAndTopArtistShare() {
        val artists = listOf(SpotifyArtist(id = "a"), SpotifyArtist(id = "b"))
        val stats = WrappedStats.from(artists, listOf(track("a", 90), track("a", 80), track("b", 40)))
        assertEquals(70, stats.mainstreamScore)
        assertEquals("Mainstream", stats.tasteLabel)
        assertEquals(2, stats.topArtistTrackCount)
        assertEquals(2, stats.distinctArtistsInTracks)
    }

    @Test
    fun emptyDataIsSafe() {
        val stats = WrappedStats.from(emptyList(), emptyList())
        assertNull(stats.topGenre)
        assertNull(stats.mainstreamScore)
        assertNull(stats.tasteLabel)
    }
}
