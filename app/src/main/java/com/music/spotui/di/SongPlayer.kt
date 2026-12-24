package com.music.spotui.di

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.utils.YouTubeUrlParser
import com.metrolist.music.constants.AudioQuality
import com.metrolist.music.utils.YTPlayerUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin

/**
 * Plays audio resolved from YouTube. The `song` argument is a "title artist"
 * search query (set by the Spotify-backed data layer): it's matched to a
 * YouTube video, whose stream URL is resolved via the ported [YTPlayerUtils]
 * flow (cipher / PoToken / sabr) and handed to ExoPlayer.
 */
object SongPlayer {
    private const val TAG = "SongPlayer"
    private const val SPOTIFY_TRACK_PREFIX = "spotify:track:"
    private var player: ExoPlayer? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Cache of resolved stream URLs keyed by the "title artist" query, so replays
    // and prefetched neighbours start instantly instead of re-hitting the network.
    private val streamCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    // Which engine each cached stream came from ("YouTube", "Lossless • …") so a
    // cache hit can restore the correct source badge.
    private val sourceCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    // ── Lossless (Soulseek FLAC) ──
    @Volatile var losslessStreaming = true

    // Source kill-switches. The Spotify web player is currently broken (off).
    // YouTube is the last-resort fallback, kept on so tracks no other source has
    // still play — with the wrong-song guards
    // (videoId match check + artist/title scoring + candidate fallback).
    @Volatile var webPlayerEnabled = false
    @Volatile var youtubeEnabled = true

    // ── Deezer ──
    // When enabled and a Deezer account is logged in (ARL stored), playback tries
    // Deezer FIRST (ISRC → Deezer track → encrypted CDN stream, decrypted on the
    // fly by DeezerDataSource). Quality follows the account tier: free → MP3 128,
    // Premium → MP3 320 / FLAC. Falls back to Soulseek/YouTube on any miss.
    @Volatile var deezerEnabled = true

    // Soulseek P2P as the last lossless fallback (see SoulseekSource).
    @Volatile var soulseekEnabled = true

    // Which engine is feeding the CURRENT track, for the on-screen source badge.
    // "Lossless" (Soulseek) is NOT Spotify — surfaced so the
    // user knows real Spotify vs a lossless copy vs the YouTube fallback.
    @Volatile var currentSource: String = "YouTube"
        private set
    // Human-readable quality of the CURRENT stream (e.g. "FLAC 16-bit",
    // "OPUS 141 kbps"), shown next to the source badge.
    @Volatile var currentQuality: String = ""
        private set
    private val qualityCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    // Maps a "title artist" play query -> the track's real Spotify id, so the
    // lossless resolver can be seeded from a play site that only has the query.
    // Populated centrally whenever the queue changes (see CurrentSongState).
    private val trackIdRegistry = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val alternativeKeyRegistry = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Register query→spotifyTrackId pairs so lossless can be resolved by query. */
    fun registerLossless(pairs: List<Pair<String, String>>) {
        pairs.forEach { (query, spotifyId) ->
            if (query.isNotBlank() && spotifyId.isNotBlank()) trackIdRegistry[query] = spotifyId
        }
    }

    fun registerAlternativeKeys(pairs: List<Pair<String, String>>) {
        pairs.forEach { (query, key) ->
            if (query.isNotBlank() && key.isNotBlank()) alternativeKeyRegistry[query] = key
        }
    }

    // Whether each play query is the explicit version on Spotify, so the YouTube
    // fallback can pick the matching (explicit vs clean) edit.
    private val explicitRegistry = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** Register query→explicit pairs (populated whenever the queue changes). */
    fun registerExplicit(pairs: List<Pair<String, Boolean>>) {
        pairs.forEach { (query, explicit) ->
            if (query.isNotBlank()) explicitRegistry[query] = explicit
        }
    }

    // Expected track length (ms) per query, from Spotify — lets the YouTube match
    // reject a same-title song by a different artist (different duration).
    private val durationRegistry = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** Register query→durationMs pairs (populated whenever the queue changes). */
    fun registerDuration(pairs: List<Pair<String, Int>>) {
        pairs.forEach { (query, ms) ->
            if (query.isNotBlank() && ms > 0) durationRegistry[query] = ms
        }
    }

    data class TrackMatchMetadata(
        val title: String,
        val artist: String,
        val album: String,
        val isrc: String = "",
    )

    private val metadataRegistry =
        java.util.concurrent.ConcurrentHashMap<String, TrackMatchMetadata>()
    // GQL track objects do not consistently carry the explicit flag. Keep this
    // separate from explicitRegistry so the model's default `false` is not
    // mistaken for a confirmed clean track.
    private val spotifyMetadataRepaired = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Register query→Spotify metadata pairs for strict YouTube result scoring. */
    fun registerMetadata(pairs: List<Pair<String, TrackMatchMetadata>>) {
        pairs.forEach { (query, meta) ->
            if (query.isNotBlank() && meta.title.isNotBlank()) metadataRegistry[query] = meta
        }
    }
    // Tracks which query is the latest play request so a slow resolve for an old
    // tap doesn't clobber a newer one (fast switching).
    @Volatile private var currentRequest: String = ""
    // Next queue track already appended to the player (its play query), so ExoPlayer
    // moves on by itself without passing through ENDED/IDLE (#67: Android Auto left
    // Now Playing on that gap). Null when nothing is queued ahead.
    @Volatile private var preloadedNext: String? = null
    @Volatile private var preloading = false

    /** Fired (main thread) when the player moved on to the preloaded track [query]. */
    @Volatile var onPreloadedTrackStarted: ((query: String) -> Unit)? = null

    // Request and position of the last re-resolve after a mid-play error.
    @Volatile private var retriedRequest: String? = null
    @Volatile private var retriedAtMs: Long = 0L
    @Volatile private var retryCount: Int = 0

    init {
        scope.launch {
            com.music.spotui.network.NetworkMonitor.events.collect { event ->
                when (event) {
                    is com.music.spotui.network.NetworkMonitor.NetworkEvent.TransportChanged -> {
                        Log.d(TAG, "Network transport changed — invalidating IP-bound stream caches")
                        streamCache.clear()
                        sourceCache.clear()
                        qualityCache.clear()
                    }
                    is com.music.spotui.network.NetworkMonitor.NetworkEvent.NetworkLost -> {
                        Log.d(TAG, "Network lost — clearing stream caches")
                        streamCache.clear()
                    }
                    is com.music.spotui.network.NetworkMonitor.NetworkEvent.NetworkRestored -> {
                        Log.d(TAG, "Network restored")
                    }
                }
            }
        }
    }

    // Latest track metadata (title / artist / cover URL) so the MediaItem we build
    // carries it into the system media notification. Set via [setNowPlayingMeta]
    // (driven by CurrentSongState) just before / as playback starts.
    @Volatile private var metaTitle: String = ""
    @Volatile private var metaArtist: String = ""
    @Volatile private var metaCover: String = ""

    fun setNowPlayingMeta(title: String, artist: String, coverUri: String) {
        metaTitle = title
        metaArtist = artist
        metaCover = coverUri
    }

    /**
     * Build a stable playback identity for Spotify tracks. The full value is used
     * as cache/registry key, while only the text after "|" is sent to YouTube
     * search. This prevents same-title/same-artist tracks from reusing each
     * other's resolved stream.
     */
    fun buildSpotifyPlayQuery(spotifyTrackId: String, title: String, artist: String): String {
        val searchText = listOf(cleanSpotifySearchTitle(title), artist)
            .filter { it.isNotBlank() }
            .joinToString(" ")
        return if (spotifyTrackId.isBlank()) searchText else "$SPOTIFY_TRACK_PREFIX$spotifyTrackId|$searchText"
    }

    private val featSearchPattern = Regex("""\s*[\(\[]\s*(feat|ft)\..*?[\)\]]""", RegexOption.IGNORE_CASE)

    /** What the queue registered for [song], so lossless matching needs no Spotify lookup. */
    private fun losslessTrackInfo(song: String): com.music.spotui.lossless.LosslessSource.TrackInfo {
        val meta = metadataRegistry[song] ?: return com.music.spotui.lossless.LosslessSource.TrackInfo()
        return com.music.spotui.lossless.LosslessSource.TrackInfo(
            title = meta.title,
            artist = meta.artist.substringBefore(",").trim(),
            durationSec = (durationRegistry[song] ?: 0) / 1000,
            isrc = meta.isrc,
        )
    }

    private fun cleanSpotifySearchTitle(title: String): String =
        title.replace(featSearchPattern, "").trim()

    private fun searchTextForPlayback(song: String): String =
        if (song.startsWith(SPOTIFY_TRACK_PREFIX) && song.contains('|')) {
            song.substringAfter('|').ifBlank { song }
        } else {
            song
        }

    private fun spotifyTrackIdForPlayback(song: String): String? =
        if (song.startsWith(SPOTIFY_TRACK_PREFIX)) {
            song.removePrefix(SPOTIFY_TRACK_PREFIX).substringBefore('|').takeIf { it.isNotBlank() }
        } else {
            null
        }

    fun videoIdFromYouTubeLink(text: String): String? =
        YouTubeUrlParser.extractVideoId(text)
            ?: text.trim().takeIf { it.matches(Regex("""[A-Za-z0-9_-]{11}""")) }

    fun invalidateResolvedStream(song: String) {
        streamCache.remove(song)
        sourceCache.remove(song)
        qualityCache.remove(song)
    }

    fun playSong(song: String, context: Context) {
        val appContext = context.applicationContext
        appCtx = appContext
        currentRequest = song
        retriedRequest = null
        preloadedNext = null
        // A manual play (tap / next / prev) supersedes any in-flight crossfade.
        cancelCrossfade()
        // Do not keep the previous track audible while this request resolves.
        // Otherwise the UI can show the newly tapped track while old audio keeps
        // playing for several seconds, or forever if resolution fails.
        runCatching {
            player?.pause()
            player?.clearMediaItems()
        }

        // Podcast episodes are encoded as "episode:<id>" queries — play them via the
        // Spotify web player's episode page (same engine as tracks).
        if (song.startsWith("episode:") && webPlayerEnabled && SpotifyWebPlayer.canPlay &&
            com.music.spotui.data.preferences.isWebPlaybackEnabled(appContext)
        ) {
            runCatching { player?.pause() }
            currentSource = "Spotify"
            currentQuality = ""
            SpotifyWebPlayer.playEpisode(song.removePrefix("episode:"))
            return
        }

        // Downloaded tracks ALWAYS play the local file — even with Spotify web
        // playback on. (Web is now the default and used to run first, so a
        // downloaded track streamed from Spotify instead of playing offline.)
        val downloadedPath = com.music.spotui.data.preferences.downloadedPathForQuery(appContext, song)
        if (downloadedPath == null && webPlayerEnabled &&
            // Experimental: stream through Spotify's own web player (real Spotify audio,
            // no bypass) when enabled AND the device WebView has Widevine. Otherwise
            // fall through to the normal YouTube/FLAC engine so playback is never silent.
            com.music.spotui.data.preferences.isWebPlaybackEnabled(appContext) &&
            SpotifyWebPlayer.canPlay
        ) {
            val spotifyId = trackIdRegistry[song] ?: spotifyTrackIdForPlayback(song)
            if (spotifyId != null) {
                runCatching { player?.pause() }
                currentSource = "Spotify"
                currentQuality = ""
                SpotifyWebPlayer.play(spotifyId)
                return
            }
            Log.w(TAG, "web playback on but no Spotify id for query: $song — using fallback engine")
        }
        scope.launch {
            try {
                if (wantsQuickStart(song, appContext)) {
                    quickStartThenUpgrade(song, appContext)
                    return@launch
                }
                val streamUrl = resolveStreamUrlWithRetry(song, appContext, forPlayback = true) ?: run {
                    // Tell the user instead of silently leaving the request on.
                    if (currentRequest == song) withContext(Dispatchers.Main) {
                        android.widget.Toast.makeText(
                            appContext, "Couldn't find a playable stream for this track",
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                        // Signal failure so the queue can advance past this track
                        // instead of going silent (issue 3: playlist stalls on bad stream).
                        onStreamFailed?.invoke(song)
                    }
                    return@launch
                }
                // A newer tap superseded this one while we were resolving — drop it.
                if (currentRequest != song) return@launch
                startStream(song, streamUrl, appContext)
            } catch (e: Exception) {
                Log.e(TAG, "playSong failed for query: $song", e)
            }
        }
    }

    private suspend fun startStream(
        song: String, streamUrl: String, appContext: Context,
        mimeType: String? = streamMimeType(streamUrl), lookahead: Boolean = true,
    ) {
        withContext(Dispatchers.Main) {
            if (currentRequest != song) return@withContext
            ensurePlayer(appContext)
            player!!.setMediaItem(buildMediaItem(streamUrl, mimeType))
            player!!.prepare()
            // Restored session: continue from where the last run stopped.
            if (song == restoreQuery && restorePositionMs > 0) {
                player!!.seekTo(restorePositionMs)
            }
            restoreQuery = null
            player!!.playWhenReady = true
        }
        startPositionWatch()
        // A replay (stream cached, so no quick start) upgrades too; quick start calls it itself.
        if (lookahead) upgradeToFlac(song, appContext)
    }

    private fun streamFailed(song: String, appContext: Context) {
        if (currentRequest != song) return
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(
                appContext, "Couldn't find a playable stream for this track", android.widget.Toast.LENGTH_SHORT,
            ).show()
            onStreamFailed?.invoke(song)
        }
    }

    // A FLAC takes seconds (Tidal/Qobuz) to minutes (Soulseek), so a fresh lossless track
    // starts on the usual source (Deezer / YouTube) and switches over when the FLAC is ready.
    private fun wantsQuickStart(song: String, ctx: Context): Boolean =
        losslessStreaming && losslessOn(ctx) &&
            com.music.spotui.data.preferences.currentStreamingQuality(ctx).lossless &&
            !song.startsWith("content://") && !song.startsWith("file://") &&
            !streamCache.containsKey(song) &&
            com.music.spotui.data.preferences.downloadedPathForQuery(ctx, song) == null &&
            alternativeStreamForPlayback(song, ctx) == null &&
            (trackIdRegistry[song] ?: spotifyTrackIdForPlayback(song)) != null

    private fun soulseekOn(ctx: Context): Boolean =
        soulseekEnabled && com.music.spotui.data.preferences.isSoulseekEnabled(ctx)

    private fun mornyeOn(ctx: Context): Boolean = com.music.spotui.data.preferences.isMornyeEnabled(ctx)

    private fun losslessOn(ctx: Context): Boolean = mornyeOn(ctx) || soulseekOn(ctx)

    /** A FLAC already fetched for [key]: Tidal/Qobuz's cache, then Soulseek's. */
    private fun cachedLossless(ctx: Context, key: String): Pair<java.io.File, String>? {
        if (mornyeOn(ctx)) com.music.spotui.lossless.MornyeSource.cached(ctx, key)?.let { return it.file to it.provider }
        if (soulseekOn(ctx)) com.music.spotui.soulseek.SoulseekSource.cached(ctx, key)?.let { return it to "Soulseek" }
        return null
    }

    /** Fetch a FLAC: Tidal/Qobuz first (seconds), then Soulseek (minutes). Blocking. */
    private fun fetchLossless(ctx: Context, key: String, trackInfo: com.music.spotui.lossless.LosslessSource.TrackInfo, wanted: () -> Boolean): Pair<java.io.File, String>? {
        // Tidal/Qobuz match exactly by ISRC; look it up when the queue didn't carry it.
        val info = if (trackInfo.isrc.isNotBlank() || !key.matches(Regex("[0-9A-Za-z]{22}"))) trackInfo else
            runCatching { kotlinx.coroutines.runBlocking { com.metrolist.spotify.Spotify.track(key).getOrNull()?.isrc } }
                .getOrNull()?.takeIf { it.isNotBlank() }?.let { trackInfo.copy(isrc = it) } ?: trackInfo
        if (mornyeOn(ctx)) {
            runCatching { com.music.spotui.lossless.MornyeSource.flac(ctx, key, info, wanted) }
                .onFailure { Log.w(TAG, "Tidal/Qobuz lookup failed: ${it.message}") }
                .getOrNull()?.let { return it.file to it.provider }
        }
        if (soulseekOn(ctx) && info.artist.isNotBlank() && wanted()) {
            runCatching { com.music.spotui.soulseek.SoulseekSource.flac(ctx, key, info.title, info.artist, info.durationSec, wanted) }
                .getOrNull()?.let { return it to "Soulseek" }
        }
        return null
    }

    private fun soulseekKey(song: String): String =
        trackIdRegistry[song] ?: spotifyTrackIdForPlayback(song) ?: song.hashCode().toUInt().toString()

    /**
     * Fetch the playing [song]'s FLAC in the background and switch to it seamlessly.
     * Called however a track starts (tap, gapless advance, crossfade); without that,
     * auto-advanced tracks were never upgraded. Then looks ahead to the next track.
     */
    private fun upgradeToFlac(song: String, ctx: Context) {
        val wanted = losslessStreaming && losslessOn(ctx) &&
            com.music.spotui.data.preferences.currentStreamingQuality(ctx).lossless &&
            !isLosslessSource(song) && !song.startsWith("content://") && !song.startsWith("file://") &&
            com.music.spotui.data.preferences.downloadedPathForQuery(ctx, song) == null &&
            alternativeStreamForPlayback(song, ctx) == null
        if (!wanted) { soulseekLookahead(ctx); return }
        scope.launch {
            val better = losslessFetch(song, ctx)
            soulseekLookahead(ctx)
            if (better != null && currentRequest == song) swapToLossless(song, better)
        }
    }

    /**
     * Fetch [song] as FLAC (Tidal/Qobuz, then Soulseek; blocking) and remember it as the
     * song's stream. Null when no source has a matching file.
     */
    private fun losslessFetch(song: String, ctx: Context, wanted: () -> Boolean = { currentRequest == song }): String? {
        val info = losslessTrackInfo(song)
        if (info.title.isBlank()) return null
        val (file, provider) = fetchLossless(ctx, soulseekKey(song), info, wanted) ?: return null
        val url = android.net.Uri.fromFile(file).toString()
        streamCache[song] = url
        sourceCache[song] = "Lossless • $provider"
        qualityCache[song] = "FLAC"
        return url
    }

    // One look-ahead at a time; the client moves one file at a time anyway.
    private val lookaheadLock = kotlinx.coroutines.sync.Mutex()

    /**
     * Fetch the next queued track's FLAC from Soulseek while this one plays, so it
     * starts lossless instead of upgrading a minute in. Only the next track: a
     * skipped song's file is wasted data.
     */
    private fun soulseekLookahead(ctx: Context) {
        if (!losslessOn(ctx) || !losslessStreaming || !youtubeEnabled) return
        if (!com.music.spotui.data.preferences.currentStreamingQuality(ctx).lossless) return
        val state = boundState ?: return
        if (lookaheadLock.isLocked) return
        scope.launch {
            lookaheadLock.withLock {
                val next = withContext(Dispatchers.Main) {
                    val q = state.queue.value
                    val cur = q.indexOfFirst { it.id == state.songId.value }
                    q.getOrNull(cur + 1)?.takeIf { cur >= 0 }
                } ?: return@withLock
                val query = next.url
                if (com.music.spotui.data.preferences.downloadedPathForQuery(ctx, query) != null) return@withLock
                val key = soulseekKey(query)
                if (cachedLossless(ctx, key) != null) return@withLock
                val info = losslessTrackInfo(query)
                if (info.title.isBlank()) return@withLock
                Log.d(TAG, "look-ahead: fetching ${info.title} as FLAC")
                // Stop once it's neither next nor playing (the queue or track changed).
                fun stillWanted(): Boolean {
                    if (currentRequest == query) return true
                    val q = state.queue.value
                    val cur = q.indexOfFirst { it.id == state.songId.value }
                    return cur >= 0 && q.getOrNull(cur + 1)?.url == query
                }
                fetchLossless(ctx, key, info, ::stillWanted)
            }
        }
    }

    private fun isLosslessSource(song: String): Boolean =
        sourceCache[song]?.startsWith("Lossless") == true || qualityCache[song] == "FLAC"

    private suspend fun quickStartThenUpgrade(song: String, ctx: Context) {
        // The usual chain first (Soulseek cache, Deezer, YouTube): plays within seconds.
        val fast = resolveStreamUrl(song, ctx)
        if (currentRequest != song) return
        if (fast != null) {
            currentSource = sourceCache[song] ?: currentSource
            currentQuality = qualityCache[song].orEmpty()
            startStream(song, fast, ctx, streamMimeType(fast, sourceCache[song].orEmpty()), lookahead = false)
            upgradeToFlac(song, ctx) // no-op (just the look-ahead) when already lossless
            return
        }
        // Nothing else plays it: wait for the FLAC.
        val better = withContext(Dispatchers.IO) { losslessFetch(song, ctx) }
        soulseekLookahead(ctx)
        if (currentRequest != song) return
        if (better != null) startStream(song, better, ctx, streamMimeType(better, sourceCache[song].orEmpty()), lookahead = false)
        else streamFailed(song, ctx)
    }

    /**
     * Replace the quick-start stream with the lossless one without a gap: the FLAC
     * loads muted on a second player a few seconds ahead, starts when playback gets
     * there, and a short crossfade (the crossfade engine) hides any small offset
     * between the two masters. Falls back to a plain switch if it can't line up.
     */
    private suspend fun swapToLossless(song: String, url: String) {
        val ctx = appCtx ?: return
        val mime = streamMimeType(url, sourceCache[song].orEmpty())
        val primary = player ?: return
        val playing = withContext(Dispatchers.Main) { primary.playWhenReady && primary.isPlaying }
        if (currentRequest != song || isCrossfading) return
        if (!playing || !seamlessSwap(song, url, mime, primary, ctx)) hardSwap(song, url, mime)
    }

    private suspend fun seamlessSwap(
        song: String, url: String, mime: String?, primary: ExoPlayer, ctx: Context,
    ): Boolean {
        val leadMs = 4_000L
        val (sp, sf, sn) = withContext(Dispatchers.Main) { createPlayerWithFilter(ctx, handleAudioFocus = false) }
        val startAt = withContext(Dispatchers.Main) { primary.currentPosition + leadMs }
        isCrossfading = true // user actions now cancel this via cancelCrossfade()
        secondaryPlayer = sp
        secondaryPlayerFilter = sf
        secondaryPlayerNormalizer = sn
        pendingNextSong = null // same song: no queue/UI change when it completes
        fun stillOn() = currentRequest == song && secondaryPlayer === sp && player === primary
        withContext(Dispatchers.Main) {
            sp.setMediaItem(buildMediaItem(url, mime), startAt)
            sp.volume = 0f
            sp.playWhenReady = false
            sp.prepare()
        }
        // Wait until the FLAC is buffered at startAt, while the stream plays toward it.
        val ready = kotlinx.coroutines.withTimeoutOrNull(leadMs - 500) {
            while (withContext(Dispatchers.Main) { sp.playbackState != Player.STATE_READY }) {
                if (!stillOn()) return@withTimeoutOrNull false
                delay(50)
            }
            true
        } == true
        if (!ready || !stillOn()) {
            if (secondaryPlayer === sp) cancelCrossfade() // releases sp, restores state
            return false
        }
        // Start it the moment playback reaches startAt (a pause meanwhile: plain switch).
        while (stillOn()) {
            val (pos, playingNow) = withContext(Dispatchers.Main) { primary.currentPosition to primary.isPlaying }
            if (!playingNow) {
                cancelCrossfade()
                return false
            }
            if (pos >= startAt - 15) break
            delay(10)
        }
        if (!stillOn()) return false
        withContext(Dispatchers.Main) { sp.playWhenReady = true }
        // Audio output starts ~100-200 ms after play(), so the FLAC came in that far
        // behind: a small audible jump back. Line it up while it is still muted.
        val offset = alignMuted(sp, primary, ::stillOn)
        if (!stillOn()) return false
        if (!withContext(Dispatchers.Main) { primary.isPlaying }) { cancelCrossfade(); return false }
        Log.d(TAG, "lossless lined up to ${offset} ms of the stream")
        preloadedNext = null // the promoted player starts without anything queued ahead
        performCrossfade(400, djMode = false)
        currentSource = sourceCache[song] ?: currentSource
        currentQuality = qualityCache[song].orEmpty()
        Log.d(TAG, "switched seamlessly to $currentSource for: $song")
        return true
    }

    /**
     * Nudges [sp] (playing, muted) onto [primary]'s position. Both positions are read
     * in one main-thread pass, so they describe the same instant; ExoPlayer reports
     * them from the audio output, latency included. Returns the remaining offset (ms).
     */
    private suspend fun alignMuted(sp: ExoPlayer, primary: ExoPlayer, stillOn: () -> Boolean): Long {
        var offset = 0L
        repeat(4) {
            var waited = 0
            while (stillOn() && waited < 2_000 &&
                withContext(Dispatchers.Main) { !(sp.isPlaying && sp.playbackState == Player.STATE_READY) }
            ) { delay(20); waited += 20 }
            delay(250) // the reported position settles once output is running
            val samples = (1..5).map {
                withContext(Dispatchers.Main) { sp.currentPosition - primary.currentPosition }.also { delay(30) }
            }
            offset = samples.sorted()[2] // median: one late read must not cause a seek
            if (kotlin.math.abs(offset) <= ALIGN_TOLERANCE_MS || !stillOn()) return offset
            withContext(Dispatchers.Main) { sp.seekTo((sp.currentPosition - offset).coerceAtLeast(0)) }
        }
        return offset
    }

    /** Plain switch at the same position (used when paused or if lining up failed). */
    private suspend fun hardSwap(song: String, url: String, mime: String?) = withContext(Dispatchers.Main) {
        val p = player ?: return@withContext
        if (currentRequest != song || isCrossfading) return@withContext
        val pos = p.currentPosition
        val playing = p.playWhenReady
        preloadedNext = null // setMediaItem replaces anything queued ahead
        p.setMediaItem(buildMediaItem(url, mime), pos)
        p.prepare()
        p.playWhenReady = playing
        currentSource = sourceCache[song] ?: currentSource
        currentQuality = qualityCache[song].orEmpty()
        Log.d(TAG, "switched to $currentSource at ${pos / 1000}s for: $song")
    }

    // Build a MediaItem carrying the current track's metadata so the system media
    // notification (MediaSession) shows the right title / artist / artwork.
    private fun buildMediaItem(
        streamUrl: String,
        mimeType: String? = null,
        query: String = currentRequest,
        title: String = metaTitle,
        artist: String = metaArtist,
        cover: String = metaCover,
    ): MediaItem {
        val metadata = androidx.media3.common.MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .apply { if (cover.isNotBlank()) setArtworkUri(android.net.Uri.parse(cover)) }
            .build()
        return MediaItem.Builder()
            // The play query, so a gapless transition tells us which track is now playing.
            .setMediaId(query)
            .setUri(streamUrl)
            // Hint the container so ExoPlayer picks the right source/extractor even
            // when the URL has no extension: TIDAL lossless is a DASH .mpd manifest,
            // and single-file lossless is FLAC.
            .apply { if (mimeType != null) setMimeType(mimeType) }
            .setMediaMetadata(metadata)
            .build()
    }

    /** MIME hint for a resolved stream: DASH manifest, single-file FLAC, or none. */
    private fun streamMimeType(streamUrl: String, source: String = currentSource): String? {
        val bare = streamUrl.substringBefore('?').lowercase()
        return when {
            streamUrl.startsWith("deezer://") ->
                if (streamUrl.contains("fmt=flac")) androidx.media3.common.MimeTypes.AUDIO_FLAC
                else androidx.media3.common.MimeTypes.AUDIO_MPEG
            streamUrl.startsWith("data:application/dash+xml") ||
                bare.endsWith(".mpd") || streamUrl.contains("manifest.tidal.com") || streamUrl.contains("/manifests/") ->
                androidx.media3.common.MimeTypes.APPLICATION_MPD
            bare.endsWith(".flac") || source.startsWith("Lossless") ->
                androidx.media3.common.MimeTypes.AUDIO_FLAC
            else -> null
        }
    }

    /** Warm the cache for an upcoming track (e.g. the next/previous queue item). */
    fun prefetch(song: String, context: Context) {
        if (song.isBlank() || streamCache.containsKey(song)) return
        val appContext = context.applicationContext
        // No point resolving YouTube streams while Spotify web is the engine — it's
        // wasted network/CPU that competes with the streaming audio (caused stutter).
        if (webPlaybackActive()) return
        // Lossless FLAC URLs from the backends are short-lived / single-use. Caching
        // one now + preloading a partial intro makes playback stop after ~30s when the
        // continuation hits a stale URL, so resolve those fresh at play time instead.
        if (losslessStreaming && com.music.spotui.data.preferences.currentStreamingQuality(appContext).lossless) return
        // Deezer resolves a fresh CDN url per play; a YouTube prefetch cached under
        // the same key would shadow it, so skip prefetch entirely when Deezer is on.
        if (deezerEnabled && com.music.spotui.data.preferences.isDeezerEnabled(appContext)) return
        scope.launch {
            val url = runCatching { resolveStreamUrl(song, appContext) }.getOrNull()
            if (url != null) cacheIntro(url, appContext)
        }
    }

    /**
     * Resolve the stream (Deezer or YouTube, whichever a tap would pick) for the top
     * search results while the user reads the list, so tapping one starts at once.
     * Unlike [prefetch] this runs with Deezer and Lossless on: the resolve is the same
     * one a tap does, only earlier, and a Lossless pick still upgrades after it starts.
     */
    suspend fun prefetchSearch(songs: List<com.music.spotui.data.entity.SongsModel>, context: Context) {
        val app = context.applicationContext
        if (webPlaybackActive()) return
        kotlinx.coroutines.coroutineScope {
            songs.filter { !streamCache.containsKey(it.url) }.map { song ->
                async {
                    val url = runCatching { resolveStreamUrl(song.url, app) }.getOrNull() ?: return@async
                    withContext(Dispatchers.IO) { cacheIntro(url, app) }
                    // CDN links expire (Deezer's sooner than YouTube's); don't keep one from search for long.
                    scope.launch { delay(SEARCH_PREFETCH_TTL_MS); streamCache.remove(song.url, url) }
                }
            }.forEach { it.await() }
        }
    }
    private const val SEARCH_PREFETCH_TTL_MS = 15 * 60_000L

    // ── Intro preloading (instant playback) ──
    // Resolving the stream URL hides most latency, but ExoPlayer still has to open the
    // connection and buffer the first segment on tap. We pre-cache the first ~1 MB (≈20–40s
    // of audio) of upcoming tracks into a media cache the player reads through, so a tap on a
    // preloaded track starts almost instantly. Skipped for local files (already instant) and
    // when the user turns preloading off in Settings.
    private const val PRELOAD_BYTES = 2L * 1024 * 1024

    @Volatile private var mediaCache: androidx.media3.datasource.cache.SimpleCache? = null

    internal fun mediaCache(context: Context): androidx.media3.datasource.cache.SimpleCache =
        mediaCache ?: synchronized(this) {
            mediaCache ?: androidx.media3.datasource.cache.SimpleCache(
                java.io.File(context.cacheDir, "media"),
                androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor(256L * 1024 * 1024),
                androidx.media3.database.StandaloneDatabaseProvider(context),
            ).also { mediaCache = it }
        }

    private fun cacheDataSourceFactory(context: Context): androidx.media3.datasource.cache.CacheDataSource.Factory {
        val http = androidx.media3.datasource.DefaultHttpDataSource.Factory()
            .setUserAgent(
                "Mozilla/5.0 (Linux; Android 14; Pixel) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36",
            )
            .setAllowCrossProtocolRedirects(true)
        val baseUpstream = androidx.media3.datasource.DefaultDataSource.Factory(context, http)
        val resolvedUpstream = androidx.media3.datasource.ResolvingDataSource.Factory(baseUpstream) { dataSpec ->
            val url = dataSpec.uri.toString()
            if (url.contains("googlevideo.com")) {
                dataSpec.withAdditionalHeaders(
                    com.metrolist.innertube.models.YouTubeClient.forStreamUrl(url).mediaHeaders(),
                )
            } else dataSpec
        }
        val upstream = com.music.spotui.playback.ChunkedDataSource.Factory(
            resolvedUpstream,
            2L * 1024 * 1024,
        )
        return androidx.media3.datasource.cache.CacheDataSource.Factory()
            .setCache(mediaCache(context))
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    /** Pre-cache the first [PRELOAD_BYTES] of [url] into the media cache (http(s) only). */
    private fun cacheIntro(url: String, appContext: Context) {
        if (!url.startsWith("http")) return
        if (!com.music.spotui.data.preferences.isPreloadEnabled(appContext)) return
        runCatching {
            val ds = cacheDataSourceFactory(appContext).createDataSource()
            val spec = androidx.media3.datasource.DataSpec.Builder()
                .setUri(android.net.Uri.parse(url))
                .setLength(PRELOAD_BYTES)
                .build()
            androidx.media3.datasource.cache.CacheWriter(ds, spec, null, null).cache()
        }.onFailure { Log.d(TAG, "intro preload skipped: ${it.message}") }
    }

    private suspend fun resolveStreamUrlWithRetry(
        song: String,
        appContext: Context,
        forPlayback: Boolean = false,
        maxRetries: Int = 3,
    ): String? {
        var lastResult: String? = null
        for (attempt in 1..maxRetries) {
            if (currentRequest != song && forPlayback) return null
            lastResult = resolveStreamUrl(song, appContext, forPlayback)
            if (lastResult != null) return lastResult
            if (attempt < maxRetries) {
                Log.w(TAG, "resolveStreamUrl attempt $attempt returned null for: $song — waiting for network interface to settle (attempt ${attempt + 1}/$maxRetries)")
                delay(attempt * 800L)
            }
        }
        return lastResult
    }

    // forPlayback=true only for the track actually being played — so background
    // prefetch of upcoming tracks doesn't clobber the current source badge (a
    // prefetch resolving the NEXT track via YouTube was flipping the badge to
    // "YouTube" while the current track streamed from Spotify).
    private suspend fun resolveStreamUrl(
        song: String,
        appContext: Context,
        forPlayback: Boolean = false,
    ): String? {
        // Imported local files: the play query IS the file's content:// / file:// URI.
        // ExoPlayer plays it directly (FLAC/MP3/WAV/… via its built-in extractors).
        if (song.startsWith("content://") || song.startsWith("file://")) {
            if (forPlayback) {
                currentSource = "Local file"
                currentQuality = song.substringBefore('?').substringAfterLast('.', "")
                    .uppercase().takeIf { it.length in 2..5 }.orEmpty()
            }
            return song
        }
        alternativeStreamForPlayback(song, appContext)?.let { alt ->
            invalidateResolvedStream(song)
            return when {
                alt.isLocal -> {
                    if (forPlayback) {
                        currentSource = "Alternative file"
                        currentQuality = alt.label.substringAfterLast('.', "").uppercase().takeIf { it.length in 2..5 }.orEmpty()
                    }
                    alt.value
                }
                alt.isYouTube -> {
                    if (forPlayback) {
                        currentSource = "Alternative YouTube"
                        currentQuality = ""
                    }
                    val quality = com.music.spotui.data.preferences.currentStreamingQuality(appContext)
                    val playback = resolveYtPlayback(alt.value, quality.audioQuality, appContext) ?: return null
                    if (forPlayback) currentQuality = ytQualityLabel(playback)
                    playback.streamUrl
                }
                else -> null
            }
        }
        // Offline: if this track was downloaded, play the local file instead of the network.
        com.music.spotui.data.preferences.downloadedPathForQuery(appContext, song)?.let { path ->
            if (forPlayback) {
                currentSource = "Downloaded"
                currentQuality = path.substringAfterLast('.', "").uppercase()
            }
            return android.net.Uri.fromFile(java.io.File(path)).toString()
        }
        // A FLAC fetched earlier (look-ahead or a past play) starts right away.
        if (losslessOn(appContext) && com.music.spotui.data.preferences.currentStreamingQuality(appContext).lossless) {
            cachedLossless(appContext, soulseekKey(song))?.let { (file, provider) ->
                if (forPlayback) { currentSource = "Lossless • $provider"; currentQuality = "FLAC" }
                sourceCache[song] = "Lossless • $provider"
                qualityCache[song] = "FLAC"
                return android.net.Uri.fromFile(file).toString()
            }
        }
        streamCache[song]?.let { cachedUrl ->
            // Source choices take effect immediately; never let a URL cached under the
            // previous choice silently keep using that provider.
            val cachedSource = sourceCache[song]
            val selectedSource = com.music.spotui.data.preferences.getPrimaryMusicSource(appContext)
            val sourceStillSelected = when (cachedSource) {
                "Deezer" -> selectedSource == com.music.spotui.data.preferences.MusicSource.DEEZER
                "YouTube" -> selectedSource != com.music.spotui.data.preferences.MusicSource.DEEZER
                else -> true // local, downloaded, alternative and lossless sources are independent
            }
            if (!sourceStillSelected) {
                invalidateResolvedStream(song)
            } else {
            // Cache hits must still update the badge — returning early kept the
            // previous track's label (e.g. "Downloaded") on a streamed track.
                if (forPlayback) {
                    currentSource = cachedSource ?: "YouTube"
                    currentQuality = qualityCache[song] ?: ""
                }
                return cachedUrl
            }
        }
        // Quality for the current network (Wi-Fi vs cellular), from Settings.
        val quality = com.music.spotui.data.preferences.currentStreamingQuality(appContext)


        // Deezer — preferred, but when Lossless is selected a FREE Deezer account only
        // yields MP3. In that case we HOLD the MP3 as a fallback and try the real FLAC
        // sources first, so lossless isn't silently pre-empted by Deezer MP3.
        var heldDeezer: com.music.spotui.deezer.DeezerSource.Result.Success? = null
        if (deezerEnabled && com.music.spotui.data.preferences.isDeezerEnabled(appContext)) {
            val spotifyId = trackIdRegistry[song] ?: spotifyTrackIdForPlayback(song)
            val r = kotlinx.coroutines.withTimeoutOrNull(12_000) {
                com.music.spotui.deezer.DeezerSource.resolve(
                    appContext,
                    spotifyId = spotifyId,
                    isrc = null,
                    searchQuery = searchTextForPlayback(song),
                    expectedDurationSec = (durationRegistry[song] ?: 0) / 1000,
                )
            }
            if (r is com.music.spotui.deezer.DeezerSource.Result.Success) {
                // At High, YouTube Opus (~160 kbps) beats a free account's MP3 128 (#66).
                val belowYouTube = r.lowBitrate && youtubeEnabled &&
                    quality.audioQuality == com.metrolist.music.constants.AudioQuality.HIGH
                if (r.mimeFlac || (!quality.lossless && !belowYouTube)) {
                    Log.d(TAG, "deezer ${r.qualityLabel} for: $song")
                    if (forPlayback) { currentSource = "Deezer"; currentQuality = r.qualityLabel }
                    streamCache[song] = r.uri
                    sourceCache[song] = "Deezer"
                    qualityCache[song] = r.qualityLabel
                    return r.uri
                }
                heldDeezer = r // MP3 only: try FLAC (Lossless) or YouTube (MP3 128 at High) first.
                Log.d(TAG, "deezer only ${r.qualityLabel}; trying better sources first for: $song")
            } else {
                Log.d(TAG, "deezer miss ($r), continuing for: $song")
            }
        }

        fun useHeldDeezer(r: com.music.spotui.deezer.DeezerSource.Result.Success): String {
            Log.d(TAG, "using Deezer MP3 fallback for: $song")
            if (forPlayback) { currentSource = "Deezer"; currentQuality = r.qualityLabel }
            streamCache[song] = r.uri
            sourceCache[song] = "Deezer"
            qualityCache[song] = r.qualityLabel
            return r.uri
        }
        // Deezer MP3 320 (held above) before YouTube; MP3 128 only if YouTube fails.
        heldDeezer?.takeIf { !it.lowBitrate }?.let { return useHeldDeezer(it) }
        if (!youtubeEnabled) {
            if (!youtubeEnabled) Log.w(TAG, "YouTube fallback disabled — no stream for: $song")
            return heldDeezer?.let(::useHeldDeezer)
        }
        if (forPlayback) {
            currentSource = "YouTube"
            // Clear the previous track's quality so a failed resolve can't leave
            // a stale "FLAC 24-bit" badge on a YouTube stream.
            currentQuality = ""
        }
        val playback = resolveYtPlayback(song, quality.audioQuality, appContext)
            ?: return heldDeezer?.let(::useHeldDeezer)
        val ytQuality = ytQualityLabel(playback)
        if (forPlayback) currentQuality = ytQuality
        streamCache[song] = playback.streamUrl
        sourceCache[song] = "YouTube"
        qualityCache[song] = ytQuality
        return playback.streamUrl
    }

    // e.g. "OPUS 141 kbps" from the chosen adaptive format.
    private fun ytQualityLabel(playback: YTPlayerUtils.PlaybackData): String {
        val codec = playback.format.mimeType
            .substringAfter("codecs=\"", "").substringBefore('"').substringBefore('.')
            .uppercase()
        return listOf(codec, "${playback.format.bitrate / 1000} kbps")
            .filter { it.isNotBlank() }.joinToString(" ")
    }

    private fun alternativeStreamForPlayback(
        song: String,
        appContext: Context,
    ): com.music.spotui.data.preferences.AlternativeStream? {
        val key = alternativeKeyRegistry[song]
            ?: spotifyTrackIdForPlayback(song)?.let {
                com.music.spotui.data.preferences.alternativeStreamKeyForSpotifyId(it)
            }
        return key?.let { com.music.spotui.data.preferences.getAlternativeStream(appContext, it) }
    }

    /** Fired (main thread) when the current track plays to its end. */
    @Volatile var onTrackEnded: (() -> Unit)? = null

    /** Fired (main thread) when a stream can't be resolved for [song], so the caller
     *  can skip to the next track instead of leaving playback silent. */
    @Volatile var onStreamFailed: ((String) -> Unit)? = null

    private data class CandidateScore(
        val item: SongItem,
        val score: Double,
        val titleScore: Double,
        val artistScore: Double,
        val artistEvidenceScore: Double,
        val durationScore: Double?,
        val albumScore: Double?,
        val alternatePenalty: Double,
        val unexpectedAlternates: List<String>,
    )

    private fun normalizedForMatch(value: String): String =
        value.lowercase()
            .replace(featSearchPattern, "")
            .replace(Regex("""[^\p{L}\p{Nd}\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

    private val anyLatinTransliterator by lazy {
        runCatching {
            android.icu.text.Transliterator.getInstance("Any-Latin; Latin-ASCII")
        }.getOrNull()
    }

    private fun foldLatinDiacritics(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFD)
            .replace(Regex("""\p{Mn}+"""), "")

    private fun transliterateCyrillic(value: String): String {
        val map = mapOf(
            'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d",
            'е' to "e", 'ё' to "e", 'ж' to "zh", 'з' to "z", 'и' to "i",
            'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n",
            'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t",
            'у' to "u", 'ф' to "f", 'х' to "h", 'ц' to "ts", 'ч' to "ch",
            'ш' to "sh", 'щ' to "sch", 'ъ' to "", 'ы' to "y", 'ь' to "",
            'э' to "e", 'ю' to "yu", 'я' to "ya",
        )
        return buildString {
            value.lowercase().forEach { ch ->
                append(map[ch] ?: ch)
            }
        }
    }

    private fun bigramSimilarity(a: String, b: String): Double {
        fun variants(value: String): List<String> =
            listOfNotNull(
                value,
                foldLatinDiacritics(value),
                transliterateCyrillic(value),
                anyLatinTransliterator?.transliterate(value),
            )
                .map(::normalizedForMatch)
                .filter { it.isNotBlank() }
                .distinct()

        fun score(na: String, nb: String): Double {
            if (na == nb) return 1.0
            if (na.length < 2 || nb.length < 2) return 0.0
            val aBigrams = na.windowed(2).toSet()
            val bBigrams = nb.windowed(2).toSet()
            if (aBigrams.isEmpty() || bBigrams.isEmpty()) return 0.0
            val intersection = aBigrams.count { it in bBigrams }
            return (2.0 * intersection) / (aBigrams.size + bBigrams.size)
        }
        return variants(a).maxOf { aa ->
            variants(b).maxOf { bb -> score(aa, bb) }
        }
    }

    private data class VersionMarker(
        val name: String,
        val pattern: Regex,
        val hardReject: Boolean,
    )

    private fun markerPattern(terms: String): Regex =
        Regex("""(^|\s)($terms)(\s|$)""", RegexOption.IGNORE_CASE)

    private val alternateVersionMarkers = listOf(
        VersionMarker("remix", markerPattern("""re\s*mix|rmx|club mix|dance mix|dub mix|vip mix|ремикс|рмикс"""), true),
        VersionMarker("alternate", markerPattern("""alternative|alternate|alt version|demo|demo version|unreleased|rough mix|early version|альтернатив\w*|демо|неиздан\w*|чернов\w*"""), true),
        VersionMarker("sped up", markerPattern("""sped\s*up|speed\s*up|fast version|ускоренн\w*|быстрая версия"""), true),
        VersionMarker("slowed", markerPattern("""slowed|slowed reverb|slow version|замедленн\w*|медленная версия"""), true),
        VersionMarker("nightcore", markerPattern("""nightcore|daycore"""), true),
        VersionMarker("live", markerPattern("""live|concert|session|performance|лайв|концерт|с концерта|выступлен\w*"""), true),
        VersionMarker("acoustic", markerPattern("""acoustic|unplugged|piano version|guitar version|акустик\w*|пианино|гитар\w*"""), true),
        VersionMarker("cover", markerPattern("""cover|covered by|tribute|кавер|трибьют"""), true),
        VersionMarker("karaoke", markerPattern("""karaoke|minus one|караоке|минусовка"""), true),
        VersionMarker("instrumental", markerPattern("""instrumental|no vocals|инструментал|без вокала"""), true),
        VersionMarker("mashup", markerPattern("""mashup|mash up|bootleg|rework|flip|мешап|мэшап|бутлег"""), true),
        VersionMarker("fan edit", markerPattern("""fan edit|fanmade|right version|edit audio|перезалив|перезалит\w*"""), true),
        VersionMarker("extended", markerPattern("""extended mix|extended version|12 inch|12"""), false),
        VersionMarker("radio edit", markerPattern("""radio edit|single edit|edit version"""), false),
        VersionMarker("remaster", markerPattern("""remaster|remastered|anniversary edition"""), false),
    )

    private fun versionMarkers(value: String): Set<String> {
        val normalized = normalizedForMatch(value)
        return alternateVersionMarkers
            .filter { marker -> marker.pattern.containsMatchIn(normalized) }
            .map { it.name }
            .toSet()
    }

    private fun hardVersionMarkers(names: Collection<String>): Set<String> {
        val hardNames = alternateVersionMarkers.filter { it.hardReject }.map { it.name }.toSet()
        return names.filterTo(mutableSetOf()) { it in hardNames }
    }

    private fun ytmusicTransferScore(
        candidate: SongItem,
        expected: TrackMatchMetadata,
        expectedDurationMs: Int,
    ): CandidateScore {
        var candidateTitle = candidate.title
        if (candidate.isVideoSong) {
            val split = candidateTitle.split("-", limit = 2)
            if (split.size == 2) candidateTitle = split[1].trim()
        }

        val titleScore = bigramSimilarity(candidateTitle, expected.title)
        val uploaderArtistScore = bigramSimilarity(
            candidate.artists.joinToString(" ") { it.name },
            expected.artist,
        )
        val titleArtistScore = if (candidate.isVideoSong) {
            bigramSimilarity(candidate.title.substringBefore("-"), expected.artist)
        } else {
            0.0
        }
        val artistScore = maxOf(uploaderArtistScore, titleArtistScore)

        val expectedDurationSec = expectedDurationMs / 1000.0
        val candidateDuration = candidate.duration
        val durationScore = if (expectedDurationSec > 0 && candidateDuration != null) {
            (1.0 - abs(candidateDuration - expectedDurationSec) * 2.0 / expectedDurationSec)
                .coerceIn(0.0, 1.0)
        } else {
            null
        }

        val albumScore = if (!candidate.isVideoSong && expected.album.isNotBlank()) {
            candidate.album?.name?.let { bigramSimilarity(it, expected.album) }
        } else {
            null
        }

        val expectedMarkers = versionMarkers(expected.title)
        val candidateMarkers = versionMarkers(
            listOf(
                candidate.title,
                candidate.album?.name.orEmpty(),
            ).joinToString(" "),
        )
        val unexpectedAlternates = (candidateMarkers - expectedMarkers).toList().sorted()
        val hardUnexpected = hardVersionMarkers(unexpectedAlternates).size
        val softUnexpected = unexpectedAlternates.size - hardUnexpected
        val alternatePenalty = hardUnexpected * 1.75 + softUnexpected * 0.65

        val parts = mutableListOf(titleScore, artistScore)
        durationScore?.let { parts += it * 5.0 }
        albumScore?.let { parts += it }
        val resultTypeBoost = if (candidate.isVideoSong) 1.0 else 2.0
        val baseScore = parts.average() * resultTypeBoost
        return CandidateScore(
            item = candidate,
            score = (baseScore - alternatePenalty).coerceAtLeast(0.0),
            titleScore = titleScore,
            artistScore = uploaderArtistScore,
            artistEvidenceScore = artistScore,
            durationScore = durationScore,
            albumScore = albumScore,
            alternatePenalty = alternatePenalty,
            unexpectedAlternates = unexpectedAlternates,
        )
    }

    private fun CandidateScore.isAcceptableMatch(): Boolean {
        val durationStrong = durationScore?.let { it >= 0.94 } ?: false
        val albumUseful = albumScore?.let { it >= 0.45 } ?: false
        val hasDuration = durationScore != null
        val minScore = when {
            hasDuration && item.isVideoSong -> 1.55
            hasDuration -> 2.25
            item.isVideoSong -> 0.78
            else -> 1.35
        }

        // Duration is deliberately weighted heavily, as in spotify_to_ytmusic,
        // but these gates prevent a same-length wrong-artist song from winning.
        // If Spotify did not ask for a remix/live/acoustic/etc version, do not
        // let that alternate upload win just because its title and length are close.
        // When duration is missing, allow strong title+artist/album matches
        // instead of rejecting every possible candidate.
        val hasUnexpectedHardAlternate = hardVersionMarkers(unexpectedAlternates).isNotEmpty()
        return score >= minScore &&
            !hasUnexpectedHardAlternate &&
            titleScore >= 0.45 &&
            (
                artistEvidenceScore >= 0.32 ||
                    (albumUseful && artistEvidenceScore >= 0.18) ||
                    (durationStrong && artistEvidenceScore >= 0.25)
                )
    }

    private suspend fun ensureSpotifyMatchMetadata(query: String): TrackMatchMetadata? {
        val currentMeta = metadataRegistry[query]
        val hasUsefulMeta = currentMeta?.let {
            it.title.isNotBlank() && it.artist.isNotBlank() && it.album.isNotBlank()
        } ?: false
        if (hasUsefulMeta && durationRegistry[query] != null && explicitRegistry.containsKey(query) &&
            spotifyMetadataRepaired.contains(query)) {
            return currentMeta
        }

        val spotifyId = trackIdRegistry[query] ?: spotifyTrackIdForPlayback(query) ?: return currentMeta
        val track = runCatching { com.metrolist.spotify.Spotify.track(spotifyId).getOrNull() }
            .onFailure { Log.w(TAG, "Spotify metadata repair failed for $spotifyId", it) }
            .getOrNull()
            ?: return currentMeta

        val repaired = TrackMatchMetadata(
            title = track.name,
            artist = track.artists.joinToString(", ") { it.name },
            album = track.album?.name ?: currentMeta?.album.orEmpty(),
            isrc = track.isrc.orEmpty(),
        )
        metadataRegistry[query] = repaired
        trackIdRegistry[query] = spotifyId
        explicitRegistry[query] = track.explicit
        if (track.durationMs > 0) durationRegistry[query] = track.durationMs
        spotifyMetadataRepaired += query
        return repaired
    }

    private suspend fun resolveVideoCandidates(
        query: String,
        filter: YouTube.SearchFilter = YouTube.SearchFilter.FILTER_SONG,
    ): List<String> {
        val searchText = searchTextForPlayback(query)
        // A raw YouTube videoId is 11 chars with no spaces — accept it directly.
        if (searchText.length == 11 && !searchText.contains(' ')) return listOf(searchText)
        val exactMeta = ensureSpotifyMatchMetadata(query)
        val wantExplicit = explicitRegistry[query]

        suspend fun searchSongs(text: String): List<SongItem> {
            val firstPage = YouTube.search(text, filter)
                .onFailure { Log.w(TAG, "resolveVideoId: YouTube search failed for: $text", it) }
                .getOrNull() ?: return emptyList()
            val found = firstPage.items.filterIsInstance<SongItem>().toMutableList()

            // The explicit edition is often just below the clean edition. Walk two
            // continuation pages before accepting that YouTube Music has no match.
            var continuation = firstPage.continuation
            repeat(2) {
                if (wantExplicit != true || found.any { it.explicit } || continuation == null) return@repeat
                val next = YouTube.searchContinuation(continuation!!).getOrNull() ?: return@repeat
                found += next.items.filterIsInstance<SongItem>()
                continuation = next.continuation
            }
            return found
        }

        val cleanSearch = cleanSpotifySearchTitle(searchText)
        val searchQueries = buildList {
            if (wantExplicit == true && !exactMeta?.isrc.isNullOrBlank()) add(exactMeta!!.isrc)
            add(searchText)
            if (cleanSearch.isNotBlank() && cleanSearch != searchText) add(cleanSearch)
            if (wantExplicit == true) add("$searchText explicit")
        }.distinct()
        val hits = searchQueries.flatMap { searchSongs(it) }.distinctBy { it.id }
        if (hits.isEmpty()) {
            Log.w(TAG, "resolveVideoId: no YouTube song results for: $searchText")
            return emptyList()
        }
        // YouTube's top hit is NOT always the requested song (worst for
        // non-English titles). Score every hit against the query — the query is
        // "title artist1, artist2":
        //   +2 artist match, +1 title match, +2 duration match.
        // Duration is the key disambiguator for same-title/different-artist: a
        // wrong-artist song with the same name almost always has a different
        // length, so it never ties the real track once duration is in the score.
        fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        val qn = norm(searchText)
        val wantSec = durationRegistry[query]?.let { it / 1000 }
        val scored = hits.map { h ->
            val cleanTitle = norm(h.title.substringBefore('(').substringBefore('['))
            var s = 0
            if (cleanTitle.isNotEmpty() && qn.contains(cleanTitle)) s += 1
            if (h.artists.any { a -> norm(a.name).let { it.isNotEmpty() && qn.contains(it) } }) s += 2
            // Within ~4s of the Spotify track length → very likely the same recording.
            val hDur = h.duration
            if (wantSec != null && hDur != null && kotlin.math.abs(hDur - wantSec) <= 4) s += 2
            h to s
        }
        val transferScored = if (exactMeta != null) {
            hits.map { ytmusicTransferScore(it, exactMeta, durationRegistry[query] ?: 0) }
        } else {
            emptyList()
        }
        // A hit is "verified" as the right recording when its artist matches the
        // query, OR (when we know the Spotify length) its duration is within ~4s.
        fun verified(h: SongItem): Boolean {
            val artistOk = h.artists.any { a -> norm(a.name).let { it.isNotEmpty() && qn.contains(it) } }
            val d = h.duration
            val durOk = wantSec != null && d != null && kotlin.math.abs(d - wantSec) <= 4
            return artistOk || durOk
        }
        fun isRequestedEdition(item: SongItem): Boolean = when (wantExplicit) {
            true -> item.explicit || (filter == YouTube.SearchFilter.FILTER_VIDEO &&
                Regex("\\b(explicit|uncensored)\\b", RegexOption.IGNORE_CASE).containsMatchIn(item.title))
            false -> !item.explicit
            null -> true
        }
        fun explicitFirst(list: List<SongItem>) =
            if (wantExplicit != null) list.sortedByDescending { it.explicit == wantExplicit } else list
        val ordered = if (transferScored.isNotEmpty()) {
            val accepted = transferScored
                .filter { it.isAcceptableMatch() }
                .filter { isRequestedEdition(it.item) }
                .sortedWith(
                    compareByDescending<CandidateScore> { it.item.explicit == wantExplicit || wantExplicit == null }
                        .thenByDescending { it.score }
                )
                .map { it.item }
            if (accepted.isEmpty()) {
                val best = transferScored.maxByOrNull { it.score }
                Log.w(
                    TAG,
                    "resolveVideoId: rejecting weak YouTube match for '$searchText' " +
                        "(best='${best?.item?.title}' score=${"%.2f".format(best?.score ?: 0.0)} " +
                        "title=${"%.2f".format(best?.titleScore ?: 0.0)} " +
                        "artist=${"%.2f".format(best?.artistEvidenceScore ?: 0.0)} " +
                        "duration=${"%.2f".format(best?.durationScore ?: 0.0)} " +
                        "album=${"%.2f".format(best?.albumScore ?: 0.0)} " +
                        "alt=${best?.unexpectedAlternates.orEmpty().joinToString("/")})",
                )
                return emptyList()
            }
            accepted.distinctBy { it.id }
        } else {
            // Legacy/plain queries without registered Spotify metadata: keep the
            // old best-effort ordering.
            val verifiedRanked = scored
                .filter { verified(it.first) }
                .sortedByDescending { it.second }
                .map { it.first }
            val restRanked = scored
                .filter { !verified(it.first) }
                .sortedByDescending { it.second }
                .map { it.first }
            (explicitFirst(verifiedRanked) + explicitFirst(restRanked))
                .filter(::isRequestedEdition)
                .distinctBy { it.id }
        }

        if (ordered.isEmpty()) return emptyList()
        val chosen = ordered.first()
        if (transferScored.isEmpty() && !verified(chosen)) {
            Log.w(TAG, "resolveVideoId: no verified match for: $searchText (want=${wantSec}s) — best-effort '${chosen.title}'")
        }
        val chosenScore = transferScored.firstOrNull { it.item.id == chosen.id }
        Log.d(
            TAG,
            "resolveVideoId: '$searchText' -> '${chosen.title}' by " +
                chosen.artists.joinToString { it.name } +
                " [explicit=${chosen.explicit} dur=${chosen.duration}s want=${wantSec}s id=${chosen.id}] " +
                (chosenScore?.let {
                    "score=${"%.2f".format(it.score)} title=${"%.2f".format(it.titleScore)} " +
                        "artist=${"%.2f".format(it.artistEvidenceScore)} duration=${"%.2f".format(it.durationScore ?: 0.0)} " +
                        "album=${"%.2f".format(it.albumScore ?: 0.0)} " +
                        "altPenalty=${"%.2f".format(it.alternatePenalty)} " +
                        "alt=${it.unexpectedAlternates.joinToString("/")}"
                } ?: "${ordered.count { verified(it) }} verified/${ordered.size}"),
        )
        return ordered.map { it.id }.distinct()
    }

    // ── Saved YouTube matches ──
    // Which video a track resolved to never changes (stream URLs expire in hours), so
    // it is kept across launches in an SQLite table. Opened playlists and liked songs
    // are matched ahead in the background, so tapping one goes straight to its stream.
    private const val WARM_LIMIT = 120
    private val warmQueue = java.util.concurrent.LinkedBlockingDeque<String>()
    private val warmSeen = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile private var warmJob: kotlinx.coroutines.Job? = null
    @Volatile private var warmDone = 0

    /** By Spotify id when the query carries one, so a changed search text keeps its match. */
    private fun matchKey(query: String): String =
        spotifyTrackIdForPlayback(query)?.let { "sp:$it" } ?: query

    private fun matchStore(ctx: Context) = com.music.spotui.data.local.YtMatchStore.get(ctx, ::matchKey)

    private fun savedMatch(ctx: Context, query: String): String? =
        runCatching { matchStore(ctx).get(matchKey(query)) }.getOrNull()

    private fun rememberMatch(ctx: Context, query: String, videoId: String) {
        runCatching { if (savedMatch(ctx, query) != videoId) matchStore(ctx).put(matchKey(query), videoId) }
    }

    /** Whether search should run its YouTube Music search alongside Spotify's. */
    fun searchMatchingOn(): Boolean = youtubeEnabled && !webPlaybackActive()

    /**
     * Pair Spotify search results with a YouTube Music search for the same text, run at
     * the same time, so a tapped result skips the YouTube search and goes straight to
     * its stream. Only confident matches (same scoring as playback) are saved, and a
     * saved match is never replaced: a miss just falls back to the usual lookup.
     */
    fun matchSearchResults(songs: List<com.music.spotui.data.entity.SongsModel>, ytHits: List<SongItem>, context: Context) {
        if (ytHits.isEmpty()) return
        val app = context.applicationContext
        for (song in songs) {
            if (spotifyTrackIdForPlayback(song.url) == null || savedMatch(app, song.url) != null) continue
            val meta = TrackMatchMetadata(title = song.title, artist = song.singer, album = song.album, isrc = "")
            val best = ytHits
                .filter { it.explicit == song.explicit } // same edition, as playback picks
                .map { ytmusicTransferScore(it, meta, song.durationMs) }
                .filter { it.isAcceptableMatch() }
                .maxByOrNull { it.score } ?: continue
            Log.d(TAG, "search match: '${song.title}' -> '${best.item.title}' (${best.item.id}) score=${"%.2f".format(best.score)}")
            rememberMatch(app, song.url, best.item.id)
        }
    }

    /**
     * Queue YouTube matching for [queries] not matched yet. [first]: an opened playlist,
     * matched before what was queued earlier (liked songs). Wi-Fi only, at most
     * [WARM_LIMIT] searches per launch, 2 s apart so YouTube's bot check stays quiet.
     * Needs the songs registered (CurrentSongState.registerForPlayback) for accurate scoring.
     */
    fun warmMatches(queries: List<String>, context: Context, first: Boolean = false) {
        val app = context.applicationContext
        if (!youtubeEnabled || webPlaybackActive()) return
        // Deezer streams these itself; YouTube is only its fallback.
        if (deezerEnabled && com.music.spotui.data.preferences.isDeezerEnabled(app)) return
        val fresh = queries.filter { it.isNotBlank() && warmSeen.add(it) }
        if (first) fresh.asReversed().forEach(warmQueue::addFirst) else fresh.forEach(warmQueue::addLast)
        if (warmJob?.isActive == true) return
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        warmJob = scope.launch {
            var matched = 0
            while (isActive && warmDone < WARM_LIMIT) {
                val q = warmQueue.pollFirst() ?: break
                if (savedMatch(app, q) != null) continue
                if (cm.isActiveNetworkMetered) { warmQueue.clear(); warmSeen.clear(); break }
                runCatching { resolveVideoCandidates(q).firstOrNull() }.getOrNull()?.let { rememberMatch(app, q, it); matched++ }
                warmDone++
                kotlinx.coroutines.delay(2_000)
            }
            if (matched > 0) Log.d(TAG, "matched $matched songs ahead (${runCatching { matchStore(app).count() }.getOrDefault(0)} saved)")
        }
    }

    /**
     * Resolves a playable YouTube stream for [query], falling back through up to
     * 3 ranked video candidates when one has no obtainable stream.
     */
    internal suspend fun resolveYtPlayback(
        query: String,
        audioQuality: com.metrolist.music.constants.AudioQuality,
        appContext: Context,
    ): YTPlayerUtils.PlaybackData? =
        // The PoToken/solver WebViews wait on JS callbacks with no deadline; a hung
        // WebView left playback at 0:00 forever (#95, #79) instead of failing over.
        kotlinx.coroutines.withTimeoutOrNull(45_000L) {
            resolveYtPlaybackUnbounded(query, audioQuality, appContext)
        } ?: null.also { Log.w(TAG, "YouTube resolve failed or timed out for: ${searchTextForPlayback(query)}") }

    private suspend fun resolveYtPlaybackUnbounded(
        query: String,
        audioQuality: com.metrolist.music.constants.AudioQuality,
        appContext: Context,
    ): YTPlayerUtils.PlaybackData? {
        val connectivityManager =
            appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val tried = mutableSetOf<String>()
        suspend fun tryIds(ids: List<String>): YTPlayerUtils.PlaybackData? {
            for (videoId in ids) {
                if (!tried.add(videoId)) continue
                // One hung candidate must not use up the whole budget.
                (kotlinx.coroutines.withTimeoutOrNull(15_000L) {
                    YTPlayerUtils.playerResponseForPlayback(
                        videoId = videoId,
                        audioQuality = audioQuality,
                        connectivityManager = connectivityManager,
                    )
                } ?: Result.failure(java.io.IOException("timed out"))).fold(
                    onSuccess = { rememberMatch(appContext, query, videoId); return it },
                    onFailure = { Log.w(TAG, "stream failed for $videoId (${it.message}) — trying next candidate for: ${searchTextForPlayback(query)}") },
                )
            }
            return null
        }
        // The video that played last time: skips the search and Spotify metadata lookup.
        savedMatch(appContext, query)?.let { id -> tryIds(listOf(id))?.let { return it } }
        tryIds(resolveVideoCandidates(query).take(3))?.let { return it }
        if (!com.music.spotui.data.preferences.isVideoFallbackEnabled(appContext)) {
            Log.w(TAG, "song candidates exhausted and video fallback disabled for: ${searchTextForPlayback(query)}")
            return null
        }
        // Song results exhausted (e.g. every official upload is age-restricted and
        // we're not signed in to YouTube). Regular video uploads — lyric videos,
        // reuploads — usually aren't age-gated: last-resort pass over those.
        Log.w(TAG, "song candidates exhausted, trying video search for: ${searchTextForPlayback(query)}")
        tryIds(resolveVideoCandidates(query, YouTube.SearchFilter.FILTER_VIDEO).take(3))?.let { return it }
        Log.e(TAG, "All YouTube candidates failed for: ${searchTextForPlayback(query)}")
        return null
    }

    private fun buildAudioAttributes() =
        androidx.media3.common.AudioAttributes.Builder()
            .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(androidx.media3.common.C.USAGE_MEDIA)
            .build()

    /**
     * Build an ExoPlayer that reads through the shared media cache (so preloaded intro
     * bytes are reused) and carries its own [CrossfadeFilterAudioProcessor] so the DJ-style
     * low/high-pass sweep can be applied per track during a crossfade. The filter is
     * disabled (pass-through) outside a crossfade, so there's no overhead in normal playback.
     *
     * @param handleAudioFocus true for the active/session player, false for the transient
     *   secondary (incoming) player so it doesn't fight the primary for focus mid-fade.
     */
    data class PlayerBundle(
        val player: ExoPlayer,
        val filter: com.music.spotui.audio.CrossfadeFilterAudioProcessor,
        val normalizer: com.music.spotui.audio.LoudnessNormalizerAudioProcessor,
    )

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun createPlayerWithFilter(
        context: Context,
        handleAudioFocus: Boolean,
    ): PlayerBundle {
        val filter = com.music.spotui.audio.CrossfadeFilterAudioProcessor()
        val normalizer = com.music.spotui.audio.LoudnessNormalizerAudioProcessor().apply {
            enabled = volumeNormalizationEnabled
            targetLufs = targetLufsLevel
        }
        val renderers = object : androidx.media3.exoplayer.DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): androidx.media3.exoplayer.audio.AudioSink =
                androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessorChain(
                        androidx.media3.exoplayer.audio.DefaultAudioSink.DefaultAudioProcessorChain(
                            filter,
                            normalizer,
                        ),
                    ).build()
        }
        val p = ExoPlayer.Builder(context)
            .setMediaSourceFactory(
                androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
                    // Routes deezer:// URIs to the decrypting DeezerDataSource and
                    // everything else through the normal cached HTTP stack.
                    com.music.spotui.deezer.DeezerAwareDataSourceFactory(cacheDataSourceFactory(context)),
                ),
            )
            .setRenderersFactory(renderers)
            .setAudioAttributes(buildAudioAttributes(), handleAudioFocus)
            .setHandleAudioBecomingNoisy(handleAudioFocus)
            .build()
        return PlayerBundle(p, filter, normalizer)
    }

    private fun ensurePlayer(context: Context) {
        appCtx = context.applicationContext
        if (player == null) {
            // Seed normalization preferences
            volumeNormalizationEnabled = com.music.spotui.data.preferences.isNormalizeVolumeEnabled(context)
            targetLufsLevel = when (com.music.spotui.data.preferences.getLoudnessLevel(context)) {
                "QUIET" -> com.music.spotui.audio.LoudnessNormalizerAudioProcessor.TARGET_QUIET
                "LOUD" -> com.music.spotui.audio.LoudnessNormalizerAudioProcessor.TARGET_LOUD
                else -> com.music.spotui.audio.LoudnessNormalizerAudioProcessor.TARGET_NORMAL
            }
            val bundle = createPlayerWithFilter(context, handleAudioFocus = true)
            player = bundle.player
            currentPlayerFilter = bundle.filter
            currentPlayerNormalizer = bundle.normalizer
            bundle.player.addListener(midPlayErrorListener)
            onPlayerCreated?.invoke(bundle.player)
        }
    }

    /**
     * Catches ExoPlayer errors that happen mid-stream (expired CDN URL, network drop,
     * HTTP 403/404, decode failure, etc.) — none of which were previously handled,
     * so the player would silently go idle.
     *
     * IO errors (2xxx) get one re-resolve attempt: the cached URL is discarded and a
     * fresh one is fetched; if that succeeds we resume from where we left off.
     * Non-IO errors (decode, DRM, etc.) skip straight to the next track.
     */
    private val midPlayErrorListener = object : Player.Listener {
        // Track end is detected here, not in the UI: Compose stops when the screen is
        // off or the app is in the background, so the queue used to stall there.
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val query = mediaItem?.mediaId ?: return
            if (query != preloadedNext) return
            // Gapless move onto the preloaded track: it is now the current request.
            preloadedNext = null
            currentRequest = query
            retriedRequest = null
            val p = player ?: return
            if (p.currentMediaItemIndex > 0) p.removeMediaItems(0, p.currentMediaItemIndex)
            appCtx?.let { ctx ->
                scope.launch { resolveStreamUrl(query, ctx, forPlayback = true) } // badge
                upgradeToFlac(query, ctx)
            }
            onPreloadedTrackStarted?.invoke(query)
        }

        // Play/pause from the notification, headset or car goes straight to the player;
        // mirror it so the in-app button doesn't keep showing the old state.
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!isCrossfading) boundState?.updatePlayingState(playWhenReady)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            // Mid-crossfade the outgoing player may end first; the blend advances itself.
            // An emptied playlist also reports ENDED (playSong clears it on every tap);
            // treating that as a finished song skipped the track the user just picked.
            if (playbackState == Player.STATE_ENDED && !isCrossfading &&
                (player?.mediaItemCount ?: 0) > 0
            ) onTrackEnded?.invoke()
        }

        override fun onPlayerError(error: PlaybackException) {
            // A queued-ahead track can fail after the player moved onto it.
            val song = player?.currentMediaItem?.mediaId?.takeIf { it.isNotBlank() }
                ?: currentRequest.takeIf { it.isNotBlank() } ?: return
            preloadedNext = null
            Log.w(TAG, "mid-play error for $song: ${error.errorCodeName} (code ${error.errorCode})")
            // Drop the cached URL — it may have expired (Deezer CDN, YouTube signing).
            streamCache.remove(song)
            sourceCache.remove(song)
            val ctx = appCtx ?: run { onStreamFailed?.invoke(song); return }
            // Re-resolve again only if playback got further since the last one: YouTube
            // can 403 a stream after ~1 min (#76, #48), and each fresh URL plays on. A URL
            // that fails at the same spot again is dead, so skip instead of looping.
            val pos = player?.currentPosition ?: 0L
            if (retriedRequest != song) {
                retriedRequest = song
                retryCount = 0
            }
            retryCount++
            val isNetworkError = error.errorCode in 2000..2999 ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
            val canRetry = isNetworkError && (retryCount <= 3 || pos > retriedAtMs + 10_000L)
            retriedAtMs = pos
            scope.launch {
                if (canRetry) {
                    // Backoff delay so transient network handoffs (WiFi <-> Cellular, 5G <-> 4G) settle
                    delay(1_200L * retryCount.coerceAtMost(3))
                    // User may have manually skipped while we were waiting — bail if so.
                    if (currentRequest != song) return@launch
                    val fresh = resolveStreamUrlWithRetry(song, ctx, forPlayback = true)
                    if (fresh != null && currentRequest == song) {
                        val savedPos = withContext(Dispatchers.Main) { player?.currentPosition ?: 0L }
                        withContext(Dispatchers.Main) {
                            player?.setMediaItem(buildMediaItem(fresh, streamMimeType(fresh)))
                            player?.prepare()
                            if (savedPos > 5_000L) player?.seekTo(savedPos)
                            player?.play()
                        }
                        return@launch
                    }
                }
                // Non-IO error or re-resolve failed — advance to the next track.
                withContext(Dispatchers.Main) { onStreamFailed?.invoke(song) }
            }
        }
    }

    /** The live ExoPlayer instance (may be null before first play). */
    val exoPlayer: ExoPlayer? get() = player

    /** Make sure the player exists (used by the media-session service). */
    fun ensureCreated(context: Context) = ensurePlayer(context.applicationContext)

    /** Notified right after the ExoPlayer is built so the session can attach to it. */
    @Volatile var onPlayerCreated: ((ExoPlayer) -> Unit)? = null

    fun isPlaying(): Boolean {
        if (webPlaybackActive()) return SpotifyWebPlayer.isPlaying
        return player?.isPlaying ?: false
    }

    fun webPlaybackActive(): Boolean {
        if (!webPlayerEnabled) return false
        val ctx = appCtx ?: return false
        // Spotify web playback needs: user hasn't opted out, the WebView actually has
        // Widevine, AND the user is logged into Spotify (sp_dc). Missing any of these
        // → fall back to the YouTube/FLAC engine so playback is never silent.
        return com.music.spotui.data.preferences.isWebPlaybackEnabled(ctx) &&
            SpotifyWebPlayer.canPlay &&
            com.music.spotui.data.api.SpotifySession.spDc(ctx).isNotBlank()
    }

    // ── Session restore (survive app restarts) ──
    // Set at launch from the persisted playback state; the first playSong for
    // this query seeks to the saved position, and play() with an empty player
    // re-resolves the track instead of doing nothing.
    @Volatile private var restoreQuery: String? = null
    @Volatile private var restorePositionMs: Long = 0L

    fun setRestorePoint(query: String, positionMs: Long) {
        if (query.isBlank()) return
        restoreQuery = query
        restorePositionMs = positionMs.coerceAtLeast(0L)
    }

    fun play() {
        if (webPlaybackActive()) { SpotifyWebPlayer.resume(); return }
        // Fresh launch: nothing loaded yet — resume the restored session track.
        if ((player?.mediaItemCount ?: 0) == 0) {
            val q = restoreQuery
            val ctx = appCtx
            if (q != null && ctx != null) { playSong(q, ctx); return }
        }
        player?.play()
    }

    fun pause() {
        cancelCrossfade()
        if (webPlaybackActive()) { SpotifyWebPlayer.pause(); return }
        player?.let {
            it.playWhenReady = false
            // Remember where we stopped so a relaunch can resume mid-track.
            appCtx?.let { ctx ->
                val pos = it.currentPosition
                if (pos > 0) com.music.spotui.data.preferences.saveLastPosition(ctx, pos)
            }
        }
    }

    fun stop() {
        cancelCrossfade()
        player?.stop()
    }

    fun seekTo(position: Long) {
        cancelCrossfade()
        if (webPlaybackActive()) { SpotifyWebPlayer.seekTo(position); return }
        player?.seekTo(position)
    }

    fun release() {
        positionWatchJob?.cancel()
        cancelCrossfade()
        player?.release()
        player = null
    }

    fun getDuration(): Long {
        if (webPlaybackActive()) return SpotifyWebPlayer.durationMs
        return player?.duration ?: 0L
    }

    fun getCurrentPosition(): Long {
        if (webPlaybackActive()) return SpotifyWebPlayer.positionMs
        return player?.currentPosition ?: 0L
    }

    fun isPrepared(): Boolean {
        val playerState = player?.playbackState
        return playerState != null && playerState != ExoPlayer.STATE_IDLE && playerState != ExoPlayer.STATE_ENDED
    }

    // ── Crossfade + DJ-style mixing ──
    // The end of the current track is blended into the start of the next over a user-set
    // window (Settings). A second, transient ExoPlayer plays the incoming track while the
    // primary fades out; volumes follow an equal-power (cos/sin) curve so total loudness
    // stays constant. In DJ mode, the outgoing track is low-passed (treble drops out) and the
    // incoming track high-passed (bass fills in) via per-player [CrossfadeFilterAudioProcessor]s,
    // swept on an S-curve — like a real DJ mixer. When the blend finishes the secondary player
    // is promoted to primary and the media session is re-bound to it via [onPlayerSwapped].
    private const val CF_LPF_START_HZ = 20000f
    // Close enough to blend without a flam or a jump (a few audio buffers).
    private const val ALIGN_TOLERANCE_MS = 25L
    // Head start for resolving and buffering the next track before its crossfade.
    private const val CROSSFADE_LEAD_MS = 10_000L
    private const val CF_LPF_END_HZ = 200f
    private const val CF_HPF_START_HZ = 2000f
    private const val CF_HPF_END_HZ = 20f
    private const val CF_SIGMOID_K = 6f

    @Volatile private var appCtx: Context? = null
    @Volatile private var boundState: CurrentSongState? = null
    @Volatile private var currentPlayerFilter: com.music.spotui.audio.CrossfadeFilterAudioProcessor? = null
    @Volatile private var secondaryPlayer: ExoPlayer? = null
    @Volatile private var secondaryPlayerFilter: com.music.spotui.audio.CrossfadeFilterAudioProcessor? = null
    @Volatile private var currentPlayerNormalizer: com.music.spotui.audio.LoudnessNormalizerAudioProcessor? = null
    @Volatile private var secondaryPlayerNormalizer: com.music.spotui.audio.LoudnessNormalizerAudioProcessor? = null

    @Volatile var volumeNormalizationEnabled: Boolean = true
        set(value) {
            field = value
            currentPlayerNormalizer?.enabled = value
            secondaryPlayerNormalizer?.enabled = value
        }

    @Volatile var targetLufsLevel: Float = com.music.spotui.audio.LoudnessNormalizerAudioProcessor.TARGET_NORMAL
        set(value) {
            field = value
            currentPlayerNormalizer?.targetLufs = value
            secondaryPlayerNormalizer?.targetLufs = value
        }

    @Volatile private var isCrossfading = false
    @Volatile private var crossfadeJob: kotlinx.coroutines.Job? = null
    @Volatile private var positionWatchJob: kotlinx.coroutines.Job? = null
    @Volatile private var pendingNextSong: com.music.spotui.data.entity.SongsModel? = null
    @Volatile private var pendingNextSongIdx: Int = 0

    /** Notified (on the main thread) when the active ExoPlayer instance changes after a
     *  crossfade, so the media session can re-bind to the promoted player. */
    @Volatile var onPlayerSwapped: ((ExoPlayer) -> Unit)? = null

    /** Give the player access to the shared queue/now-playing state so it can advance the
     *  app's notion of "current track" itself when a crossfade fires. Called once at startup. */
    fun bindState(state: CurrentSongState) { boundState = state }

    fun isCrossfadeActive(): Boolean = isCrossfading

    private fun sigmoid(t: Float): Float = 1.0f / (1.0f + exp(-CF_SIGMOID_K * (t - 0.5f)))

    private fun expInterpolate(start: Float, end: Float, t: Float): Float {
        if (start <= 0f || end <= 0f) return end
        return exp(ln(start) + (ln(end) - ln(start)) * t).toFloat()
    }

    /** Cancel an in-flight crossfade and tear down the secondary player, restoring the
     *  primary to full volume with its filter disabled. Safe to call when not crossfading. */
    private fun cancelCrossfade() {
        if (!isCrossfading && secondaryPlayer == null) return
        crossfadeJob?.cancel()
        crossfadeJob = null
        currentPlayerFilter?.enabled = false
        secondaryPlayerFilter?.enabled = false
        runCatching { secondaryPlayer?.release() }
        secondaryPlayer = null
        secondaryPlayerFilter = null
        player?.volume = 1f
        isCrossfading = false
        pendingNextSong = null
    }

    /** (Re)start the loop that watches playback position and fires a crossfade as the
     *  current track approaches its end. */
    private var posSaveTick = 0

    private fun startPositionWatch() {
        positionWatchJob?.cancel()
        positionWatchJob = scope.launch {
            while (isActive) {
                kotlinx.coroutines.delay(250)
                val ctx = appCtx ?: continue
                // Persist the position every ~3s so a relaunch resumes mid-track.
                if (++posSaveTick % 12 == 0 && !webPlaybackActive()) {
                    player?.let { p ->
                        val pos = withContext(Dispatchers.Main) {
                            if (p.isPlaying) p.currentPosition else -1L
                        }
                        if (pos > 0) {
                            com.music.spotui.data.preferences.saveLastPosition(ctx, pos)
                            // ~3 s since the last tick (12 × 250 ms), for Wrapped's minutes.
                            com.music.spotui.data.preferences.addYearListenedMs(ctx, 3_000)
                        }
                    }
                }
                if (isCrossfading) continue
                val crossfadeMs = com.music.spotui.data.preferences.getCrossfadeMs(ctx)
                managePreload(ctx, crossfadeMs)
                if (crossfadeMs <= 0) continue
                val state = boundState ?: continue
                if (state.repeat.value) continue // repeat-one loops the same track
                val p = player ?: continue
                val playing = withContext(Dispatchers.Main) { p.isPlaying }
                if (!playing) continue
                val dur = withContext(Dispatchers.Main) { p.duration }
                val pos = withContext(Dispatchers.Main) { p.currentPosition }
                if (dur <= 0 || pos < 0) continue
                if (pos >= dur - crossfadeMs - CROSSFADE_LEAD_MS) {
                    triggerCrossfade(ctx, crossfadeMs)
                }
            }
        }
    }

    /**
     * Queue the next track inside ExoPlayer ~30 s before the current one ends, so it
     * starts gaplessly and the session never reports "stopped" between tracks.
     * Crossfade and repeat keep their own paths; a stale preload is removed.
     */
    private suspend fun managePreload(ctx: Context, crossfadeMs: Int) {
        val state = boundState ?: return
        val p = player ?: return
        val next = withContext(Dispatchers.Main) {
            val q = state.queue.value
            val cur = q.indexOfFirst { it.id == state.songId.value }
            q.getOrNull(cur + 1)?.takeIf { cur >= 0 }
        }
        val wanted = next?.url?.takeIf { crossfadeMs <= 0 && !state.repeat.value && !webPlaybackActive() }
        val queued = preloadedNext
        if (queued != null && queued != wanted) {
            // Repeat/crossfade turned on or the queue changed: drop the queued track.
            withContext(Dispatchers.Main) {
                if (p.mediaItemCount > 1) p.removeMediaItems(1, p.mediaItemCount)
            }
            preloadedNext = null
        }
        if (wanted == null || preloadedNext != null || preloading) return
        val (pos, dur, ready) = withContext(Dispatchers.Main) {
            Triple(p.currentPosition, p.duration, p.playbackState == Player.STATE_READY && p.mediaItemCount == 1)
        }
        if (!ready || dur <= 0 || dur - pos > 30_000L) return
        val song = next
        preloading = true
        try {
            val url = runCatching { resolveStreamUrl(song.url, ctx) }.getOrNull() ?: return
            withContext(Dispatchers.Main) {
                // Only if nothing changed while resolving.
                if (player !== p || p.mediaItemCount != 1 || state.queue.value.none { it.url == song.url }) return@withContext
                val mime = streamMimeType(url, sourceCache[song.url].orEmpty())
                p.addMediaItem(buildMediaItem(url, mime, song.url, song.title, song.singer, song.coverUri))
                preloadedNext = song.url
                Log.d(TAG, "queued next track ahead: ${song.title}")
            }
        } finally {
            preloading = false
        }
    }

    /** Begin blending the current track into the next queue item. */
    private fun triggerCrossfade(ctx: Context, configuredMs: Int) {
        if (isCrossfading) return
        val state = boundState ?: return
        val q = state.queue.value
        if (q.isEmpty()) return
        val cur = q.indexOfFirst { it.id == state.songId.value }
        if (cur < 0 || cur >= q.size - 1) return // last track ends normally
        val nextSong = q[cur + 1]
        isCrossfading = true
        scope.launch {
            try {
                // Not forPlayback: the badge would switch while the old track still plays.
                val nextUrl = resolveStreamUrl(nextSong.url, ctx) ?: run {
                    abandonCrossfade(); return@launch
                }
                // Buffer the next track silently, then start the blend at the usual point.
                // Deezer is resolved and decrypted only now (never prefetched), so fading
                // in straight after prepare() faded the old track out over silence.
                val sp = withContext(Dispatchers.Main) {
                    val (sp, sf, sn) = createPlayerWithFilter(ctx, handleAudioFocus = false)
                    secondaryPlayer = sp
                    secondaryPlayerFilter = sf
                    secondaryPlayerNormalizer = sn
                    sp.setMediaItem(buildMediaItem(
                        nextUrl, streamMimeType(nextUrl, sourceCache[nextSong.url].orEmpty()),
                        nextSong.url, nextSong.title, nextSong.singer, nextSong.coverUri,
                    ))
                    sp.volume = 0f
                    sp.prepare()
                    sp
                }
                val readyBy = System.currentTimeMillis() + CROSSFADE_LEAD_MS + configuredMs
                while (true) {
                    val (spState, left) = withContext(Dispatchers.Main) {
                        if (secondaryPlayer !== sp) return@withContext null // cancelled (skip, tap)
                        val p = player
                        sp.playbackState to when {
                            p == null || p.playbackState == Player.STATE_ENDED -> -1L
                            p.duration > 0 -> p.duration - p.currentPosition
                            else -> 0L
                        }
                    } ?: return@launch
                    if (spState == Player.STATE_READY && left <= configuredMs) break
                    if (spState == Player.STATE_IDLE || left < 0 || System.currentTimeMillis() > readyBy) {
                        Log.w(TAG, "crossfade: next track not ready in time, playing it normally")
                        abandonCrossfade(); return@launch
                    }
                    kotlinx.coroutines.delay(100)
                }
                // Effective duration: never longer than the real time left on the outgoing track.
                val remaining = withContext(Dispatchers.Main) {
                    val p = player ?: return@withContext configuredMs.toLong()
                    val d = p.duration; val ps = p.currentPosition
                    if (d > 0 && ps >= 0) (d - ps) else configuredMs.toLong()
                }
                val effectiveMs = minOf(configuredMs.toLong(), remaining).coerceAtLeast(1000L).toInt()
                val djMode = com.music.spotui.data.preferences.isCrossfadeDjMode(ctx)

                // Stash for finalizeCrossfade, which updates the UI when the new track
                // is the sole audio source (not at blend-start while the old track fades).
                pendingNextSong = nextSong
                pendingNextSongIdx = cur + 1
                // Pre-load metadata so buildMediaItem() tags the secondary player correctly.
                setNowPlayingMeta(nextSong.title, nextSong.singer, nextSong.coverUri)
                withContext(Dispatchers.Main) { sp.playWhenReady = true }
                performCrossfade(effectiveMs, djMode)
            } catch (e: Exception) {
                Log.e(TAG, "crossfade failed", e)
                cancelCrossfade()
            }
        }
    }

    /** Drop a pending crossfade; if the old track ended meanwhile (its ENDED is
     *  ignored while crossfading), advance the queue the normal way. */
    private suspend fun abandonCrossfade() = withContext(Dispatchers.Main) {
        cancelCrossfade()
        if (player?.playbackState == Player.STATE_ENDED) onTrackEnded?.invoke()
    }

    private suspend fun performCrossfade(effectiveMs: Int, djMode: Boolean) {
        val steps = 50
        val delayPerStep = (effectiveMs / steps).coerceAtLeast(20)
        if (djMode) {
            currentPlayerFilter?.apply {
                filterType = com.music.spotui.audio.BiquadFilter.FilterType.LOW_PASS
                cutoffFrequencyHz = CF_LPF_START_HZ; enabled = true
            }
            secondaryPlayerFilter?.apply {
                filterType = com.music.spotui.audio.BiquadFilter.FilterType.HIGH_PASS
                cutoffFrequencyHz = CF_HPF_START_HZ; enabled = true
            }
        }
        crossfadeJob?.cancel()
        val job = scope.launch {
            try {
                for (step in 0..steps) {
                    if (!isActive) break
                    val progress = step.toFloat() / steps
                    val angle = (progress * PI / 2).toFloat()
                    withContext(Dispatchers.Main) {
                        player?.volume = cos(angle)
                        secondaryPlayer?.volume = sin(angle)
                        if (djMode) {
                            val fp = sigmoid(progress)
                            currentPlayerFilter?.cutoffFrequencyHz = expInterpolate(CF_LPF_START_HZ, CF_LPF_END_HZ, fp)
                            secondaryPlayerFilter?.cutoffFrequencyHz = expInterpolate(CF_HPF_START_HZ, CF_HPF_END_HZ, fp)
                        }
                    }
                    kotlinx.coroutines.delay(delayPerStep.toLong())
                }
                finalizeCrossfade()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            }
        }
        crossfadeJob = job
        job.join()
    }

    private suspend fun finalizeCrossfade() {
        withContext(Dispatchers.Main) {
            val incoming = secondaryPlayer ?: run { isCrossfading = false; return@withContext }
            val old = player
            // Promote the incoming (secondary) player to primary.
            currentPlayerFilter?.enabled = false
            secondaryPlayerFilter?.enabled = false
            player = incoming
            currentPlayerFilter = secondaryPlayerFilter
            currentPlayerNormalizer = secondaryPlayerNormalizer
            secondaryPlayer = null
            secondaryPlayerFilter = null
            secondaryPlayerNormalizer = null
            incoming.volume = 1f
            // The promoted player now owns audio focus / becoming-noisy handling.
            incoming.setAudioAttributes(buildAudioAttributes(), /* handleAudioFocus = */ true)
            incoming.setHandleAudioBecomingNoisy(true)
            // Error recovery and end-of-track detection follow the promoted player.
            incoming.addListener(midPlayErrorListener)
            runCatching { old?.stop(); old?.release() }
            isCrossfading = false
            // Now that the new track is the sole audio source, switch the in-app UI
            // (cover art, canvas, title) and update the playback identity for error recovery.
            pendingNextSong?.let { next ->
                currentRequest = next.url
                sourceCache[next.url]?.let { currentSource = it }
                currentQuality = qualityCache[next.url].orEmpty()
                appCtx?.let { upgradeToFlac(next.url, it) }
                boundState?.updateSongState(
                    next.coverUri, next.title, next.singer, true,
                    next.id, pendingNextSongIdx, next.album,
                )
                pendingNextSong = null
            }
            // Re-bind the media session to the new player.
            onPlayerSwapped?.invoke(incoming)
        }
        // Watch the newly-promoted track for its own end.
        startPositionWatch()
    }

    // ── Sleep timer ──
    // Pauses playback after a delay. A new call replaces any pending timer;
    // passing 0 (or calling cancelSleepTimer) clears it.
    @Volatile private var sleepJob: kotlinx.coroutines.Job? = null
    @Volatile var sleepTimerEndAt: Long = 0L
        private set

    fun setSleepTimer(durationMillis: Long) {
        sleepJob?.cancel()
        if (durationMillis <= 0L) {
            sleepTimerEndAt = 0L
            return
        }
        sleepTimerEndAt = System.currentTimeMillis() + durationMillis
        sleepJob = scope.launch {
            kotlinx.coroutines.delay(durationMillis)
            withContext(Dispatchers.Main) { pause() }
            sleepTimerEndAt = 0L
        }
    }

    fun cancelSleepTimer() {
        sleepJob?.cancel()
        sleepJob = null
        sleepTimerEndAt = 0L
    }
}
