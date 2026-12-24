package com.music.spotui.ui.viewmodel

import android.graphics.Bitmap
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.scanner.SpotifyCodeDecoder
import com.music.spotui.ui.repository.AppRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

sealed class ScanResult {
    data class Playlist(val id: String, val title: String) : ScanResult()
    data class Album(val name: String, val title: String) : ScanResult()
    data class Artist(val name: String, val title: String) : ScanResult()
    data class Show(val id: String, val title: String) : ScanResult()
    data class Track(val song: SongsModel) : ScanResult()
    data class Error(val message: String) : ScanResult()
}

@HiltViewModel
class ScannerViewModel @Inject constructor(
    private val repository: AppRepository
) : ViewModel() {

    private val _scanResult = MutableSharedFlow<ScanResult>(replay = 0)
    val scanResult: SharedFlow<ScanResult> = _scanResult

    private var isResolving = false

    fun processBarcodePayload(payload: String) {
        if (isResolving) return
        val trimmed = payload.trim()

        val playlistId = when {
            trimmed.contains("open.spotify.com/playlist/") ->
                trimmed.substringAfter("open.spotify.com/playlist/").substringBefore("?").substringBefore("/")
            trimmed.startsWith("spotify:playlist:") ->
                trimmed.substringAfter("spotify:playlist:")
            else -> null
        }
        if (playlistId != null) {
            viewModelScope.launch { _scanResult.emit(ScanResult.Playlist(playlistId, "Spotify Playlist")) }
            return
        }

        val albumName = when {
            trimmed.contains("open.spotify.com/album/") ->
                trimmed.substringAfter("open.spotify.com/album/").substringBefore("?").substringBefore("/")
            trimmed.startsWith("spotify:album:") ->
                trimmed.substringAfter("spotify:album:")
            else -> null
        }
        if (albumName != null) {
            viewModelScope.launch { _scanResult.emit(ScanResult.Album(albumName, "Spotify Album")) }
            return
        }

        val artistName = when {
            trimmed.contains("open.spotify.com/artist/") ->
                trimmed.substringAfter("open.spotify.com/artist/").substringBefore("?").substringBefore("/")
            trimmed.startsWith("spotify:artist:") ->
                trimmed.substringAfter("spotify:artist:")
            else -> null
        }
        if (artistName != null) {
            viewModelScope.launch { _scanResult.emit(ScanResult.Artist(artistName, "Spotify Artist")) }
            return
        }

        val showId = when {
            trimmed.contains("open.spotify.com/show/") ->
                trimmed.substringAfter("open.spotify.com/show/").substringBefore("?").substringBefore("/")
            trimmed.startsWith("spotify:show:") ->
                trimmed.substringAfter("spotify:show:")
            else -> null
        }
        if (showId != null) {
            viewModelScope.launch { _scanResult.emit(ScanResult.Show(showId, "Spotify Podcast")) }
            return
        }

        val trackId = when {
            trimmed.contains("open.spotify.com/track/") ->
                trimmed.substringAfter("open.spotify.com/track/").substringBefore("?").substringBefore("/")
            trimmed.startsWith("spotify:track:") ->
                trimmed.substringAfter("spotify:track:")
            else -> null
        }
        if (trackId != null) {
            resolveTrack(trackId)
            return
        }

        if (trimmed.startsWith("spotify:") || trimmed.contains("spotify.com")) {
            val key = trimmed.substringAfterLast(":").substringAfterLast("/")
            viewModelScope.launch { _scanResult.emit(ScanResult.Playlist(key, "Spotify Media")) }
        }
    }

    fun processRecognizedText(lines: List<String>) {
        if (isResolving) return
        // Filter out very short or noisy strings
        val meaningful = lines.map { it.trim() }.filter { it.length >= 3 && !it.equals("spotify", ignoreCase = true) }
        if (meaningful.isEmpty()) return

        // Prefer lines like "Today's Top Hits" or song/artist titles
        val candidate = meaningful.maxByOrNull { it.length } ?: return

        isResolving = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                repository.searchEverything(candidate).collect { resp ->
                    if (resp is Response.Success) {
                        val results = resp.data
                        when {
                            results.playlists.isNotEmpty() -> {
                                val p = results.playlists.first()
                                _scanResult.emit(ScanResult.Playlist(p.spotifyId, p.name))
                                isResolving = false
                            }
                            results.songs.isNotEmpty() -> {
                                val s = results.songs.first()
                                _scanResult.emit(ScanResult.Track(s))
                                isResolving = false
                            }
                            results.albums.isNotEmpty() -> {
                                val a = results.albums.first()
                                _scanResult.emit(ScanResult.Album(a.name, a.name))
                                isResolving = false
                            }
                            results.artists.isNotEmpty() -> {
                                val art = results.artists.first()
                                _scanResult.emit(ScanResult.Artist(art.name, art.name))
                                isResolving = false
                            }
                            else -> {
                                isResolving = false
                            }
                        }
                    } else if (resp is Response.Error) {
                        isResolving = false
                    }
                }
            } catch (e: Exception) {
                Log.e("ScannerViewModel", "OCR resolve error", e)
                isResolving = false
            }
        }
    }

    fun processBitmap(bitmap: Bitmap) {
        if (isResolving) return
        viewModelScope.launch(Dispatchers.Default) {
            val codeUri = SpotifyCodeDecoder.decodeBitmap(bitmap)
            if (codeUri != null) {
                withContext(Dispatchers.Main) {
                    processBarcodePayload(codeUri)
                }
            }
        }
    }

    private fun resolveTrack(trackId: String) {
        isResolving = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                repository.searchEverything(trackId).collect { resp ->
                    if (resp is Response.Success) {
                        val track = resp.data.songs.firstOrNull()
                        if (track != null) {
                            _scanResult.emit(ScanResult.Track(track))
                        } else {
                            _scanResult.emit(ScanResult.Playlist(trackId, "Track"))
                        }
                        isResolving = false
                    } else if (resp is Response.Error) {
                        isResolving = false
                    }
                }
            } catch (e: Exception) {
                Log.e("ScannerViewModel", "Resolve track error", e)
                isResolving = false
            }
        }
    }

    fun resetState() {
        isResolving = false
    }
}

