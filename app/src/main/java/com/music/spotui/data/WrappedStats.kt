package com.music.spotui.data

import com.metrolist.spotify.models.SpotifyArtist
import com.metrolist.spotify.models.SpotifyTrack

/** The numbers behind the Wrapped story, from Spotify's top artists and tracks. */
data class WrappedStats(
    val artists: List<SpotifyArtist>,
    val tracks: List<SpotifyTrack>,
    /** Most listened genre (weighted by artist rank), or null when none are tagged. */
    val topGenre: String?,
    val genreCount: Int,
    /** 0–100: how mainstream the top tracks are (Spotify popularity); null when unknown. */
    val mainstreamScore: Int?,
    /** Top tracks by the #1 artist. */
    val topArtistTrackCount: Int,
    val distinctArtistsInTracks: Int,
) {
    val tasteLabel: String?
        get() = when {
            mainstreamScore == null -> null
            mainstreamScore >= 70 -> "Mainstream"
            mainstreamScore >= 45 -> "Explorer"
            else -> "Underground"
        }

    companion object {
        fun from(artists: List<SpotifyArtist>, tracks: List<SpotifyTrack>): WrappedStats {
            // Higher-ranked artists count more, so the #1 artist's genre outweighs a
            // genre shared by a few artists far down the list.
            val genreScore = HashMap<String, Int>()
            artists.forEachIndexed { i, a ->
                a.genres.forEach { g -> genreScore[g] = (genreScore[g] ?: 0) + (artists.size - i) }
            }
            val popularity = tracks.mapNotNull { it.popularity }
            val topArtistId = artists.firstOrNull()?.id
            return WrappedStats(
                artists = artists,
                tracks = tracks,
                topGenre = genreScore.maxByOrNull { it.value }?.key?.let(::titleCase),
                genreCount = genreScore.size,
                mainstreamScore = popularity.takeIf { it.isNotEmpty() }?.average()?.toInt(),
                topArtistTrackCount = tracks.count { t -> t.artists.any { it.id == topArtistId } },
                distinctArtistsInTracks = tracks.flatMap { t -> t.artists.map { it.id } }.toSet().size,
            )
        }

        private fun titleCase(s: String) =
            s.split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
    }
}
