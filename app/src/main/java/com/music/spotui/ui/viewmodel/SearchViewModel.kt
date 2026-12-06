package com.music.spotui.ui.viewmodel

import androidx.compose.runtime.State
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.SearchResults
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.ui.repository.AppRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val repository: AppRepository,
    private val currentSongState: CurrentSongState,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
) : ViewModel() {

    private val _songs : MutableStateFlow<Response<List<SongsModel>>> = MutableStateFlow(Response.Loading())
    val songs : StateFlow<Response<List<SongsModel>>> = _songs

    private val _results : MutableStateFlow<Response<SearchResults>> = MutableStateFlow(Response.Success(SearchResults()))
    val results : StateFlow<Response<SearchResults>> = _results

    val likeState = currentSongState.likeState

    val currentSongId: State<Int> get() = currentSongState.songId


    fun updateLikeState(likeState : Boolean){
        currentSongState.updateLikeState(likeState)
    }

    private var searchJob: Job? = null

    init {
        // Start empty — results come from live searches, not the rate-limited
        // personalized top-tracks feed (which returned 429 and blanked the screen).
        _songs.value = Response.Success(emptyList())
    }

    fun updateQueue(songs: List<SongsModel>) = currentSongState.updateQueue(songs)

    /**
     * Start playback of a single search result as a *radio*, the way Spotify does:
     * the queue becomes just this track, then Spotify-recommended tracks (seeded from
     * it) are appended as they load — instead of queuing the rest of the search list
     * (which made playback "just go down the search results"). The append is skipped
     * if the user has since started something else.
     */
    fun startRadioFromSong(song: SongsModel) {
        currentSongState.updateQueue(listOf(song))
        val seed = song.spotifyTrackId
        if (seed.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            val recs = repository.provideRecommendations(listOf(seed))
            val current = currentSongState.queue.value
            // Only extend if this radio is still the active queue (user didn't tap away).
            if (current.size == 1 && current.first().id == song.id) {
                val fresh = recs.filter { it.id != song.id }
                if (fresh.isNotEmpty()) currentSongState.updateQueue(current + fresh)
            }
        }
    }

    fun updateSongState(coverUri: String, title: String, singer: String, playingState: Boolean, songId : Int, songIndex : Int = 0, album : String = "") {
        currentSongState.updateSongState(coverUri, title, singer, playingState, songId, songIndex, album)
    }

    // Only a safety net for a stuck YouTube search; results normally wait for the match.
    private val YT_WAIT_MS = 6_000L
    private val PREFETCH_WAIT_MS = 4_000L

    fun search(query: String) {
        searchJob?.cancel()
        searchJob = viewModelScope.launch(Dispatchers.IO) {
            delay(150) // short debounce for snappy real-time results
            val t0 = System.currentTimeMillis()
            if (query.isNotBlank()) publish(Response.Loading())
            // Step 1: Spotify and YouTube Music search the same text at the same time.
            val ytHits = if (query.isNotBlank() && SongPlayer.searchMatchingOn()) async {
                com.metrolist.innertube.YouTube.search(query, com.metrolist.innertube.YouTube.SearchFilter.FILTER_SONG)
                    .getOrNull()?.items?.filterIsInstance<com.metrolist.innertube.models.SongItem>().orEmpty()
                    .also { android.util.Log.d(TAG, "'$query': YouTube ${it.size} hits in ${System.currentTimeMillis() - t0} ms") }
            } else null
            val result = repository.searchEverything(query).first { it !is Response.Loading }
            android.util.Log.d(TAG, "'$query': Spotify in ${System.currentTimeMillis() - t0} ms")
            val songs = (result as? Response.Success)?.data?.songs.orEmpty()
            // Step 2: match them. Step 3: get the top streams ready. Step 4: show.
            // The list stays on the loading rows till then, so the first tap plays at once.
            var matchedNow = false
            if (songs.isNotEmpty()) {
                // Durations, explicit flags and metadata, so matching and the early resolve score as a tap would.
                currentSongState.registerForPlayback(songs)
                ytHits?.let { yt ->
                    // Only a stuck YouTube search gets past this; normally the match comes first.
                    withTimeoutOrNull(YT_WAIT_MS) { yt.await() }?.let {
                        SongPlayer.matchSearchResults(songs, it, appContext)
                        matchedNow = true
                    }
                }
                android.util.Log.d(TAG, "'$query': ${if (matchedNow) "matched" else "not matched yet"} at ${System.currentTimeMillis() - t0} ms")
                val prefetch = async { SongPlayer.prefetchSearch(songs.take(3), appContext) }
                // A slow source doesn't hold the list back for long; the prefetch carries on after.
                val ready = withTimeoutOrNull(PREFETCH_WAIT_MS) { prefetch.await() } != null
                android.util.Log.d(TAG, "'$query': streams ${if (ready) "ready" else "still loading"}, showing at ${System.currentTimeMillis() - t0} ms")
            }
            publish(result)
            // YouTube was stuck past the timeout: match once it's in.
            if (songs.isNotEmpty() && !matchedNow) ytHits?.let { SongPlayer.matchSearchResults(songs, it.await(), appContext) }
        }
    }

    private fun publish(result: Response<SearchResults>) {
        _results.value = result
        // Keep the legacy songs flow in sync for any remaining consumers.
        _songs.value = when (result) {
            is Response.Success -> Response.Success(result.data.songs)
            is Response.Error -> Response.Error(result.error)
            is Response.Loading -> Response.Loading()
        }
    }

    private companion object { const val TAG = "Search" }
}