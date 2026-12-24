package com.music.spotui.data.local

import android.content.ContentUris
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import com.music.spotui.data.preferences.getLocalSongs
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Indexes device audio files (MediaStore + imported local files) and resolves
 * Spotify local tracks (`spotify:local:...` or `isLocal=true`) to on-device audio files.
 * Also reconstructs embedded album art and track metadata from local audio files.
 */
object LocalMediaStoreScanner {

    private const val TAG = "LocalMediaStoreScanner"

    data class DeviceAudio(
        val uri: Uri,
        val title: String,
        val artist: String,
        val album: String,
        val durationMs: Long,
        val coverUri: String = "",
    )

    private val cache = ConcurrentHashMap<String, DeviceAudio>()
    @Volatile private var deviceIndex: List<DeviceAudio>? = null
    @Volatile private var lastScanTimeMs: Long = 0

    private fun normalize(str: String): String =
        str.lowercase()
            .replace(Regex("""\s*[\(\[\{].*?[\)\]\}]"""), "") // remove (feat. ...), [official], etc.
            .replace(Regex("""[^a-z0-9]"""), "")
            .trim()

    /**
     * Extracts and caches embedded album artwork from an audio file content URI.
     */
    fun extractEmbeddedArt(context: Context, audioUri: Uri, id: Long): String {
        return runCatching {
            val dir = File(context.cacheDir, "localart").apply { mkdirs() }
            val artFile = File(dir, "local_${id}.jpg")
            if (artFile.exists() && artFile.length() > 0) {
                return Uri.fromFile(artFile).toString()
            }

            val mmr = MediaMetadataRetriever()
            mmr.setDataSource(context, audioUri)
            val picture = mmr.embeddedPicture
            mmr.release()

            if (picture != null && picture.isNotEmpty()) {
                artFile.writeBytes(picture)
                Uri.fromFile(artFile).toString()
            } else {
                ""
            }
        }.getOrDefault("")
    }

    /**
     * Build or return cached index of device music files.
     * Re-scans if more than 30 seconds have elapsed.
     */
    fun getDeviceAudioList(context: Context): List<DeviceAudio> {
        val now = System.currentTimeMillis()
        val existing = deviceIndex
        if (existing != null && (now - lastScanTimeMs) < 30_000) {
            return existing
        }

        val list = mutableListOf<DeviceAudio>()

        // 1. Query MediaStore
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.ALBUM_ID,
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"

        runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                null,
                "${MediaStore.Audio.Media.TITLE} ASC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val albumIdCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val contentUri = ContentUris.withAppendedId(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id
                    )
                    val albumId = if (albumIdCol != -1) cursor.getLong(albumIdCol) else -1L

                    // Album art from MediaStore content provider or embedded tag extraction
                    var artUri = if (albumId != -1L) {
                        ContentUris.withAppendedId(
                            Uri.parse("content://media/external/audio/albumart"), albumId
                        ).toString()
                    } else ""

                    if (artUri.isBlank()) {
                        artUri = extractEmbeddedArt(context, contentUri, id)
                    }

                    list.add(
                        DeviceAudio(
                            uri = contentUri,
                            title = cursor.getString(titleCol) ?: "",
                            artist = cursor.getString(artistCol) ?: "",
                            album = cursor.getString(albumCol) ?: "",
                            durationMs = cursor.getLong(durationCol),
                            coverUri = artUri
                        )
                    )
                }
            }
        }.onFailure { Log.w(TAG, "MediaStore scan error: ${it.message}") }

        // 2. Also incorporate user-imported SAF tracks from getLocalSongs
        runCatching {
            val localTracks = getLocalSongs(context)
            localTracks.forEach { track ->
                list.add(
                    DeviceAudio(
                        uri = Uri.parse(track.url),
                        title = track.title,
                        artist = track.singer,
                        album = track.album,
                        durationMs = 0L,
                        coverUri = track.coverUri
                    )
                )
            }
        }.onFailure { Log.w(TAG, "Imported local files read error: ${it.message}") }

        deviceIndex = list
        lastScanTimeMs = now
        return list
    }

    /**
     * Matches a Spotify local track by title, artist, and optional duration tolerance.
     * Returns the matched [DeviceAudio] with resolved file URI and cover image.
     */
    fun findLocalMatchDetail(
        context: Context,
        title: String,
        artist: String = "",
        durationMs: Long = 0L,
    ): DeviceAudio? {
        val cacheKey = "$title|$artist"
        cache[cacheKey]?.let { return it }

        val normTitle = normalize(title)
        if (normTitle.isBlank()) return null
        val normArtist = normalize(artist)

        val deviceTracks = getDeviceAudioList(context)

        // Pass 1: exact title match & normalized artist match
        var match = deviceTracks.firstOrNull {
            normalize(it.title) == normTitle && (normArtist.isBlank() || normalize(it.artist).contains(normArtist) || normArtist.contains(normalize(it.artist)))
        }

        // Pass 2: duration check if available (within 4 seconds tolerance)
        if (match == null && durationMs > 5000) {
            match = deviceTracks.firstOrNull {
                normalize(it.title) == normTitle && abs(it.durationMs - durationMs) <= 4000
            }
        }

        // Pass 3: fuzzy title match (title contains or is contained in local file title)
        if (match == null) {
            match = deviceTracks.firstOrNull {
                val lt = normalize(it.title)
                (lt.contains(normTitle) || normTitle.contains(lt)) &&
                        (normArtist.isBlank() || normalize(it.artist).contains(normArtist))
            }
        }

        if (match != null) {
            // If match didn't have art yet, attempt extraction now
            if (match.coverUri.isBlank()) {
                val art = extractEmbeddedArt(context, match.uri, match.title.hashCode().toLong())
                if (art.isNotBlank()) match = match.copy(coverUri = art)
            }
            cache[cacheKey] = match
            Log.d(TAG, "Matched local track '$title' -> ${match.uri}, cover=${match.coverUri}")
            return match
        }

        return null
    }

    fun findLocalMatch(
        context: Context,
        title: String,
        artist: String = "",
        durationMs: Long = 0L,
    ): Uri? = findLocalMatchDetail(context, title, artist, durationMs)?.uri

    fun clearCache() {
        cache.clear()
        deviceIndex = null
        lastScanTimeMs = 0
    }
}
