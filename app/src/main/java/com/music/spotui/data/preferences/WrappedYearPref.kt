package com.music.spotui.data.preferences

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * This year's listening in Spotui, for Wrapped: first song, minutes listened and
 * plays per song (with the month played most) and per artist. Spotify's API has
 * none of these, so Spotui counts them itself from the first launch with Wrapped.
 */
data class YearSong(
    val title: String,
    val artist: String,
    val image: String,
    val plays: Int,
    val firstTs: Long,
    /** 0-11, or -1 when unknown. */
    val topMonth: Int,
)

data class YearStats(
    val year: Int,
    val firstPlay: YearSong?,
    val listenedMs: Long,
    /** Most played first. */
    val songs: List<YearSong>,
    val artistPlays: Map<String, Int>,
) {
    fun song(title: String, artist: String): YearSong? =
        songs.firstOrNull { it.title.equals(title, true) && it.artist.substringBefore(",").trim().equals(artist.substringBefore(",").trim(), true) }
}

private const val PREF = "WrappedYear"
private val lock = Any()

private fun yearOf(ts: Long) = Calendar.getInstance().apply { timeInMillis = ts }.get(Calendar.YEAR)
private fun monthOf(ts: Long) = Calendar.getInstance().apply { timeInMillis = ts }.get(Calendar.MONTH)

private fun load(context: Context, year: Int): JSONObject =
    context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("y$year", null)
        ?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()

private fun store(context: Context, year: Int, o: JSONObject) {
    val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    val edit = prefs.edit().putString("y$year", o.toString())
    if (!prefs.contains("since")) edit.putLong("since", System.currentTimeMillis())
    edit.apply()
}

/**
 * Whether Spotui counted all of [year]: tracking began before it started. The year
 * tracking began only covers part of it (2026 from December), so Wrapped leaves
 * its minutes, first song and play counts out instead of showing partial numbers.
 */
fun isYearFullyTracked(context: Context, year: Int): Boolean {
    val since = context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getLong("since", Long.MAX_VALUE)
    return since < Calendar.getInstance().apply { set(year, 0, 1, 0, 0, 0) }.timeInMillis
}

/** Count a play that just started. */
fun recordYearPlay(context: Context, title: String, artist: String, image: String, ts: Long = System.currentTimeMillis()) {
    if (title.isBlank()) return
    synchronized(lock) {
        val year = yearOf(ts)
        val o = load(context, year)
        val song = JSONObject().put("t", title).put("a", artist).put("i", image).put("ts", ts)
        if (!o.has("first")) o.put("first", song)
        val songs = o.optJSONObject("songs") ?: JSONObject().also { o.put("songs", it) }
        val key = "$title|$artist"
        val s = songs.optJSONObject(key) ?: JSONObject(song.toString()).put("n", 0)
            .put("m", JSONArray(List(12) { 0 })).also { songs.put(key, it) }
        s.put("n", s.optInt("n") + 1)
        if (image.isNotBlank()) s.put("i", image)
        s.optJSONArray("m")?.let { m -> val mo = monthOf(ts); m.put(mo, m.optInt(mo) + 1) }
        val artists = o.optJSONObject("artists") ?: JSONObject().also { o.put("artists", it) }
        artist.split(",").map { it.trim() }.filter { it.isNotBlank() }.forEach { a -> artists.put(a, artists.optInt(a) + 1) }
        store(context, year, o)
    }
}

/** Add listening time (called every few seconds while Spotui plays audio). */
fun addYearListenedMs(context: Context, ms: Long) {
    synchronized(lock) {
        val year = yearOf(System.currentTimeMillis())
        val o = load(context, year)
        o.put("ms", o.optLong("ms") + ms)
        store(context, year, o)
    }
}

fun getYearStats(context: Context, year: Int = yearOf(System.currentTimeMillis())): YearStats = synchronized(lock) {
    val o = load(context, year)
    fun JSONObject.toSong(): YearSong {
        val m = optJSONArray("m")
        val top = if (m == null) -1 else (0 until m.length()).maxByOrNull { m.optInt(it) }?.takeIf { m.optInt(it) > 0 } ?: -1
        return YearSong(optString("t"), optString("a"), optString("i"), optInt("n", 1), optLong("ts"), top)
    }
    val songsObj = o.optJSONObject("songs")
    val songs = songsObj?.keys()?.asSequence()?.mapNotNull { songsObj.optJSONObject(it)?.toSong() }
        ?.sortedByDescending { it.plays }?.toList().orEmpty()
    val artistsObj = o.optJSONObject("artists")
    val artists = artistsObj?.keys()?.asSequence()?.associateWith { artistsObj.optInt(it) }.orEmpty()
    YearStats(year, o.optJSONObject("first")?.toSong(), o.optLong("ms"), songs, artists)
}
