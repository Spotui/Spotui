package com.music.spotui.data

import com.metrolist.spotify.models.SpotifyArtist
import com.metrolist.spotify.models.SpotifyTrack
import com.music.spotui.data.preferences.YearStats

/** The numbers behind the Wrapped story: Spotify's top lists plus Spotui's own yearly counts. */
data class WrappedStats(
    val name: String?,
    val year: Int,
    val artists: List<SpotifyArtist>,
    val tracks: List<SpotifyTrack>,
    val artistTotal: Int,
    val trackTotal: Int,
    /** Up to five, most listened first (weighted by artist rank); empty when untagged. */
    val topGenres: List<String>,
    val genreCount: Int,
    /** 0–100: how mainstream the top tracks are (Spotify popularity); null when unknown. */
    val mainstreamScore: Int?,
    /** Top tracks by the #1 artist. */
    val topArtistTrackCount: Int,
    val listeningAge: Int?,
    /** e.g. "late 2010s". */
    val listeningEra: String?,
    val soundStatus: SoundStatus?,
    val place: ListeningPlace?,
    /** Spotui's own counts for the year (first song, minutes, plays); null when empty. */
    val local: YearStats?,
) {
    data class SoundStatus(val title: String, val text: String)
    data class ListeningPlace(val place: String, val because: String)

    val minutes: Long get() = (local?.listenedMs ?: 0) / 60_000

    companion object {
        fun from(
            name: String?,
            year: Int,
            artists: List<SpotifyArtist>,
            tracks: List<SpotifyTrack>,
            artistTotal: Int = artists.size,
            trackTotal: Int = tracks.size,
            local: YearStats? = null,
        ): WrappedStats {
            // Higher-ranked artists count more, so the #1 artist's genre outweighs a
            // genre shared by a few artists far down the list.
            val genreScore = HashMap<String, Int>()
            artists.forEachIndexed { i, a ->
                a.genres.forEach { g -> genreScore[g] = (genreScore[g] ?: 0) + (artists.size - i) }
            }
            val topGenres = genreScore.entries.sortedByDescending { it.value }.take(5).map { titleCase(it.key) }
            val popularity = tracks.mapNotNull { it.popularity }
            val score = popularity.takeIf { it.isNotEmpty() }?.average()?.toInt()
            val topArtistId = artists.firstOrNull()?.id
            val (age, era) = listeningAge(tracks, year)
            return WrappedStats(
                name = name,
                year = year,
                artists = artists,
                tracks = tracks,
                artistTotal = artistTotal,
                trackTotal = trackTotal,
                topGenres = topGenres,
                genreCount = genreScore.size,
                mainstreamScore = score,
                topArtistTrackCount = tracks.count { t -> t.artists.any { it.id == topArtistId } },
                listeningAge = age,
                listeningEra = era,
                soundStatus = soundStatus(score, genreScore.size),
                place = topGenres.firstOrNull()?.let(::place),
                local = local?.takeIf { it.songs.isNotEmpty() || it.listenedMs > 0 },
            )
        }

        /**
         * Wrapped's listening age: the age of someone who came of age (18) when the
         * music you play most came out. Median release year of the top tracks.
         */
        internal fun listeningAge(tracks: List<SpotifyTrack>, year: Int): Pair<Int?, String?> {
            val years = tracks.mapNotNull { it.album?.releaseDate?.take(4)?.toIntOrNull() }
                .filter { it in 1900..year }.sorted()
            if (years.size < 5) return null to null
            val median = years[years.size / 2]
            val part = when (median % 10) { in 0..3 -> "early"; in 4..6 -> "mid"; else -> "late" }
            return (year - median + 18).coerceIn(10, 99) to "$part ${median / 10 * 10}s"
        }

        internal fun soundStatus(score: Int?, genreCount: Int): SoundStatus? = when {
            score == null && genreCount == 0 -> null
            genreCount >= 30 && (score == null || score in 40..74) -> SoundStatus(
                "It's Complicated",
                "You're an anomaly in headphones, the \"mysterious type.\" Your listening swung between $genreCount genres, keeping everyone guessing.",
            )
            score != null && score >= 70 -> SoundStatus(
                "In the Spotlight",
                "You know every word to the hits. Your top songs scored $score out of 100 on popularity.",
            )
            score != null && score < 45 -> SoundStatus(
                "Off the Grid",
                "You dig where others don't. Your top songs scored just $score out of 100 on popularity.",
            )
            else -> SoundStatus(
                "Going Steady",
                "You know what you like and you stick to it. Loyal ears, steady heart.",
            )
        }

        internal fun place(genre: String): ListeningPlace {
            val g = genre.lowercase()
            fun has(vararg k: String) = k.any { it in g }
            return when {
                has("rap", "hip hop", "trap", "drill", "grime") -> ListeningPlace("A rooftop party in 2000s New York", "heavy bass and big verses")
                has("rock", "punk", "metal", "grunge", "emo") -> ListeningPlace("An empty pool in 1990s California", "gritty riffs and unbridled energy")
                has("house", "techno", "edm", "electro", "bass", "phonk", "dance", "trance") -> ListeningPlace("A warehouse rave in 2010s Berlin", "relentless beats and late nights")
                has("r&b", "soul", "funk") -> ListeningPlace("A late-night drive in 1990s Atlanta", "smooth grooves and slow burns")
                has("indie", "alternative", "shoegaze", "lo-fi") -> ListeningPlace("A record store basement in 2000s Brooklyn", "fuzzy guitars and quiet confessions")
                has("jazz", "blues", "classical", "swing") -> ListeningPlace("A smoky club in 1950s Paris", "brass, keys and late-night improvisation")
                has("pop", "k-pop", "disco") -> ListeningPlace("A neon roller rink in 1980s Los Angeles", "shiny hooks and big choruses")
                has("country", "folk", "americana") -> ListeningPlace("A dusty porch in 1970s Tennessee", "warm strings and honest stories")
                else -> ListeningPlace("A sunlit festival field at golden hour", "big feelings and bigger singalongs")
            }
        }

        private fun titleCase(s: String) =
            s.split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
    }
}
