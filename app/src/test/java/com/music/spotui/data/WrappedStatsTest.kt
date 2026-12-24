package com.music.spotui.data

import com.metrolist.spotify.models.SpotifyArtist
import com.metrolist.spotify.models.SpotifySimpleAlbum
import com.metrolist.spotify.models.SpotifySimpleArtist
import com.metrolist.spotify.models.SpotifyTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WrappedStatsTest {
    private fun track(artistId: String, popularity: Int? = null, released: String? = null) = SpotifyTrack(
        id = "t$artistId$popularity$released",
        artists = listOf(SpotifySimpleArtist(id = artistId)),
        popularity = popularity,
        album = SpotifySimpleAlbum(releaseDate = released),
    )

    @Test
    fun topArtistsGenreOutweighsAGenreSharedFarDown() {
        val artists = listOf(
            SpotifyArtist(id = "a", genres = listOf("hip hop")),
            SpotifyArtist(id = "b", genres = listOf("pop")),
            SpotifyArtist(id = "c", genres = listOf("pop")),
            SpotifyArtist(id = "d", genres = listOf("indie rock")),
        )
        // hip hop: 4, pop: 3 + 2 = 5 → pop first because two artists share it
        val stats = WrappedStats.from(null, 2026, artists, emptyList())
        assertEquals(listOf("Pop", "Hip Hop", "Indie Rock"), stats.topGenres)
        assertEquals(3, stats.genreCount)
    }

    @Test
    fun listeningAgeFromMedianReleaseYear() {
        val tracks = listOf("2016-01-01", "2017-05-02", "2018-03-03", "2019", "2021-07-07").map { track("a", released = it) }
        val (age, era) = WrappedStats.listeningAge(tracks, 2026)
        assertEquals(26, age)
        assertEquals("late 2010s", era)
        assertNull(WrappedStats.listeningAge(tracks.take(4), 2026).first)
    }

    @Test
    fun placeAndStatusFollowTasteAndGenres() {
        assertEquals("A rooftop party in 2000s New York", WrappedStats.place("Pop Rap").place)
        assertEquals("An empty pool in 1990s California", WrappedStats.place("Pop Rock").place)
        assertEquals("A warehouse rave in 2010s Berlin", WrappedStats.place("Hardbass").place)
        assertEquals("It's Complicated", WrappedStats.soundStatus(55, 50)?.title)
        assertEquals("In the Spotlight", WrappedStats.soundStatus(80, 5)?.title)
        assertEquals("Off the Grid", WrappedStats.soundStatus(30, 5)?.title)
        assertNull(WrappedStats.soundStatus(null, 0))
    }

    @Test
    fun tracksGiveTasteAndTopArtistShare() {
        val artists = listOf(SpotifyArtist(id = "a"), SpotifyArtist(id = "b"))
        val stats = WrappedStats.from(null, 2026, artists, listOf(track("a", 90), track("a", 80), track("b", 40)))
        assertEquals(70, stats.mainstreamScore)
        assertEquals(2, stats.topArtistTrackCount)
    }

    @Test
    fun emptyDataIsSafe() {
        val stats = WrappedStats.from(null, 2026, emptyList(), emptyList())
        assertNull(stats.mainstreamScore)
        assertNull(stats.listeningAge)
        assertNull(stats.soundStatus)
        assertNull(stats.place)
        assertNull(stats.local)
    }
}
