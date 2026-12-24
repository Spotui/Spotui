package com.music.spotui.di

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import com.music.spotui.data.entity.RepeatMode
import com.music.spotui.data.entity.ShuffleMode
import com.music.spotui.data.entity.SongsModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CurrentSongState @Inject constructor() {
    private val _title: MutableState<String> = mutableStateOf("")
    val title: State<String> get() = _title

    private val _album: MutableState<String> = mutableStateOf("")
    val album : State<String> get() = _album

    private val _singer: MutableState<String> = mutableStateOf("")
    val singer: State<String> get() = _singer

    private val _coverUri: MutableState<String> = mutableStateOf("")
    val coverUri: State<String> get() = _coverUri

    private val _playingState: MutableState<Boolean> = mutableStateOf(false)
    val playingState: State<Boolean> get() = _playingState

    private val _songIndex: MutableState<Int> = mutableStateOf(0)
    val songIndex : State<Int> get() = _songIndex

    private val _songId: MutableState<Int> = mutableStateOf(0)
    val songId : State<Int> get() = _songId

    // The actual list the user is playing (album tracks, search results, liked
    // songs…). Next/previous operate on THIS, not on a re-derived global feed.
    private val _queue: MutableState<List<SongsModel>> = mutableStateOf(emptyList())
    val queue: State<List<SongsModel>> get() = _queue

    fun updateQueue(queue: List<SongsModel>) {
        // Playback finds the current track by id, and the queue screen keys rows by
        // id, so a track listed twice (e.g. in a playlist) is queued once.
        val songs = queue.distinctBy { it.id }
        _queue.value = songs
        registerForPlayback(songs)
    }

    /** Give the stream resolvers each track's metadata, keyed by its play query. */
    fun registerForPlayback(songs: List<SongsModel>) {
        // Seed the lossless resolver: map each track's play query → its Spotify id so
        // SongPlayer can resolve a FLAC stream from a play site that only has the query.
        SongPlayer.registerLossless(songs.map { it.url to it.spotifyTrackId })
        SongPlayer.registerAlternativeKeys(songs.map {
            it.url to com.music.spotui.data.preferences.alternativeStreamKey(it)
        })
        // Seed explicit flags so the YouTube fallback picks the matching edit.
        SongPlayer.registerExplicit(songs.map { it.url to it.explicit })
        // Seed durations so the YouTube match can reject same-title wrong-artist
        // songs (they almost always have a different length).
        SongPlayer.registerDuration(songs.mapNotNull { s -> if (s.durationMs > 0) s.url to s.durationMs else null })
        // Seed exact title/artist/album metadata so the YouTube fallback can score
        // candidates against the actual Spotify track instead of only the search
        // query string.
        SongPlayer.registerMetadata(songs.map {
            it.url to SongPlayer.TrackMatchMetadata(
                title = it.title,
                artist = it.singer,
                album = it.album,
            )
        })
        // Seed the lyrics resolver with track ids so it can use Spotify's own
        // color-lyrics endpoint (exact synced lyrics) instead of LRCLIB matching.
        com.music.spotui.data.api.LyricsApi.registerTracks(songs)
    }

    val shuffleMode = mutableStateOf(ShuffleMode.OFF)
    val repeatMode = mutableStateOf(RepeatMode.OFF)
    // Legacy booleans kept in sync for existing callers
    val shuffle = mutableStateOf(false)
    val repeat = mutableStateOf(false)
    val likeState = mutableStateOf(false)

    // Autoplay state and recommendations
    val autoplayEnabled = mutableStateOf(true)
    private val _autoplaySuggestions = mutableStateOf<List<SongsModel>>(emptyList())
    val autoplaySuggestions: State<List<SongsModel>> get() = _autoplaySuggestions

    // Original queue order, kept while shuffle is on so turning it off restores
    // the list instead of leaving it permanently scrambled.
    private var unshuffledQueue: List<SongsModel>? = null
    private var lastYearPlayKey: String? = null

    fun updateAutoplaySuggestions(suggestions: List<SongsModel>) {
        val currentIds = _queue.value.mapTo(HashSet()) { it.id }
        _autoplaySuggestions.value = suggestions.filter { it.id !in currentIds }
    }

    fun consumeNextAutoplay(): SongsModel? {
        val list = _autoplaySuggestions.value
        if (list.isEmpty()) return null
        val next = list.first()
        _autoplaySuggestions.value = list.drop(1)
        return next
    }

    fun fetchAutoplaySuggestions(
        repository: com.music.spotui.ui.repository.AppRepository,
        scope: CoroutineScope,
    ) {
        val q = _queue.value
        val seeds = q.takeLast(5).mapNotNull { it.spotifyTrackId.ifBlank { null } }.distinct()
        if (seeds.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            val known = q.mapTo(HashSet()) { it.id }
            val recs = runCatching { repository.provideRecommendations(seeds) }.getOrDefault(emptyList())
            val fresh = recs.filter { it.id !in known }
            withContext(Dispatchers.Main) {
                _autoplaySuggestions.value = fresh
            }
        }
    }

    fun cycleRepeatMode(): RepeatMode {
        val next = when (repeatMode.value) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        setRepeatMode(next)
        return next
    }

    fun setRepeatMode(mode: RepeatMode) {
        repeatMode.value = mode
        repeat.value = (mode != RepeatMode.OFF)
    }

    fun cycleShuffleMode(
        repository: com.music.spotui.ui.repository.AppRepository? = null,
        scope: CoroutineScope? = null,
    ): ShuffleMode {
        val next = when (shuffleMode.value) {
            ShuffleMode.OFF -> ShuffleMode.SHUFFLE
            ShuffleMode.SHUFFLE -> ShuffleMode.SMART
            ShuffleMode.SMART -> ShuffleMode.OFF
        }
        setShuffleMode(next, repository, scope)
        return next
    }

    fun setShuffleMode(
        mode: ShuffleMode,
        repository: com.music.spotui.ui.repository.AppRepository? = null,
        scope: CoroutineScope? = null,
    ) {
        if (mode == shuffleMode.value) return
        shuffleMode.value = mode
        shuffle.value = (mode != ShuffleMode.OFF)

        val q = _queue.value
        when (mode) {
            ShuffleMode.OFF -> {
                val original = unshuffledQueue
                unshuffledQueue = null
                if (original != null && original.any { it.id == _songId.value }) {
                    // Filter out any smart-injected recommendations and restore order
                    val cleaned = q.filter { !it.isSmartRecommendation }
                    val appended = cleaned.filter { s -> original.none { it.id == s.id } }
                    val restored = original + appended
                    _queue.value = restored
                    val idx = restored.indexOfFirst { it.id == _songId.value }
                    if (idx >= 0) _songIndex.value = idx
                } else {
                    _queue.value = q.filter { !it.isSmartRecommendation }
                }
            }
            ShuffleMode.SHUFFLE -> {
                // If transitioning from SMART, remove smart recommendations first
                val baseQueue = q.filter { !it.isSmartRecommendation }
                if (unshuffledQueue == null) {
                    unshuffledQueue = baseQueue
                }
                val curIdx = baseQueue.indexOfFirst { it.id == _songId.value }
                if (curIdx >= 0) {
                    _queue.value = listOf(baseQueue[curIdx]) +
                        baseQueue.filterIndexed { i, _ -> i != curIdx }.shuffled()
                    _songIndex.value = 0
                } else {
                    _queue.value = baseQueue.shuffled()
                }
            }
            ShuffleMode.SMART -> {
                // Spotify Smart / Magic Shuffle: random shuffle + contextual recommendation injected every 3-4 songs
                if (unshuffledQueue == null) {
                    unshuffledQueue = q
                }
                val curIdx = q.indexOfFirst { it.id == _songId.value }
                val currentSong = if (curIdx >= 0) q[curIdx] else q.firstOrNull()
                val remaining = q.filter { it.id != _songId.value }.shuffled()
                val shuffledQueue = if (currentSong != null) listOf(currentSong) + remaining else remaining
                _queue.value = shuffledQueue
                _songIndex.value = 0

                // Asynchronously fetch contextual recommendations and interleave them
                if (repository != null && scope != null) {
                    val seeds = shuffledQueue.take(5).mapNotNull { it.spotifyTrackId.ifBlank { null } }.distinct()
                    if (seeds.isNotEmpty()) {
                        scope.launch(Dispatchers.IO) {
                            val known = shuffledQueue.mapTo(HashSet()) { it.id }
                            val recs = runCatching { repository.provideRecommendations(seeds) }
                                .getOrDefault(emptyList())
                                .filter { it.id !in known }
                                .map { it.copy(isSmartRecommendation = true) }

                            if (recs.isNotEmpty() && shuffleMode.value == ShuffleMode.SMART) {
                                withContext(Dispatchers.Main) {
                                    val currentQ = _queue.value.toMutableList()
                                    var recIdx = 0
                                    val merged = mutableListOf<SongsModel>()
                                    for (i in currentQ.indices) {
                                        merged.add(currentQ[i])
                                        // Insert 1 recommended track every 3 songs
                                        if ((i + 1) % 3 == 0 && recIdx < recs.size) {
                                            merged.add(recs[recIdx++])
                                        }
                                    }
                                    _queue.value = merged
                                    updateQueue(merged)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Backward-compatible toggle for simple boolean shuffle calls.
     */
    fun updateShuffleState(newShuffleState: Boolean) {
        if (newShuffleState) {
            setShuffleMode(ShuffleMode.SHUFFLE)
        } else {
            setShuffleMode(ShuffleMode.OFF)
        }
    }

    /**
     * Starts shuffled playback of a full list (the shuffle button on
     * playlist/album/liked screens): the queue becomes a shuffled copy, shuffle
     * turns on, and the caller plays the returned first track.
     */
    fun startShuffled(songs: List<SongsModel>): SongsModel? {
        if (songs.isEmpty()) return null
        unshuffledQueue = songs
        val shuffled = songs.shuffled()
        updateQueue(shuffled)
        setShuffleMode(ShuffleMode.SHUFFLE)
        return _queue.value.firstOrNull()
    }

    fun updateRepeatState(newRepeatState : Boolean){
        setRepeatMode(if (newRepeatState) RepeatMode.ALL else RepeatMode.OFF)
    }

    /** Sync the play/pause state without touching the rest of the now-playing
     *  metadata — used to reflect the web player's real state (e.g. after the
     *  system notification's pause button) back into the in-app UI. */
    fun updatePlayingState(playing: Boolean) {
        _playingState.value = playing
    }

    fun updateLikeState(newLikeState : Boolean){
        likeState.value = newLikeState
    }

    fun updateSongState(coverUri: String, title: String, singer: String, playingState: Boolean, songId : Int, songIndex : Int, album : String) {
        _coverUri.value = coverUri
        _title.value = title
        _album.value = album
        _singer.value = singer
        _playingState.value = playingState
        _songIndex.value = songIndex
        _songId.value = songId
        // Feed the system media notification (MediaSession) with the current track.
        SongPlayer.setNowPlayingMeta(title, singer, coverUri)
        // Persist the current track so a fresh launch can restore the session.
        if (playingState && title.isNotBlank()) {
            _queue.value.firstOrNull { it.id == songId }?.let { track ->
                com.music.spotui.data.preferences.saveLastPlayback(
                    com.music.spotui.MyApplication.instance, track)
            }
        }
        // Warm the lyrics cache in the background so they're already loaded by the
        // time the user opens the player / scrolls to the lyrics card.
        if (playingState && title.isNotBlank()) {
            // With the length, so a fallback match is checked against it before caching.
            val durationSec = (_queue.value.firstOrNull { it.id == songId }?.durationMs ?: 0) / 1000
            com.music.spotui.data.api.LyricsApi.prefetch(title, singer, album, durationSec)
            // Log the play into the local listening history (History & stats screen).
            com.music.spotui.data.preferences.addListeningHistory(
                com.music.spotui.MyApplication.instance,
                com.music.spotui.data.preferences.HistoryEntry(
                    ts = System.currentTimeMillis(),
                    songId = songId,
                    title = title,
                    singer = singer,
                    album = album,
                    image = coverUri,
                ),
            )
            // Wrapped's yearly counts; a resumed or re-selected song isn't a new play.
            val playKey = "$songId"
            if (playKey != lastYearPlayKey) {
                lastYearPlayKey = playKey
                com.music.spotui.data.preferences.recordYearPlay(
                    com.music.spotui.MyApplication.instance, title, singer, coverUri,
                )
            }
        }
    }
}
