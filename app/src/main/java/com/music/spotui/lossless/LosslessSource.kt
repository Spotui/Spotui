package com.music.spotui.lossless

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/** Mornye extension-backed FLAC resolver. No legacy SpotiFLAC endpoints are used. */
object LosslessSource {
    private const val TAG = "LosslessSource"

    data class FlacTrack(val url: String, val provider: String, val quality: String)

    sealed interface Result {
        data class Success(val track: FlacTrack) : Result
        data object NotFound : Result
        data class Error(val message: String) : Result
    }

    data class TrackInfo(
        val title: String = "",
        val artist: String = "",
        val durationSec: Int = 0,
        val isrc: String = "",
    )

    suspend fun resolve(
        context: Context,
        spotifyId: String,
        info: TrackInfo = TrackInfo(),
        preferHiRes: Boolean = true,
    ): Result = withContext(Dispatchers.IO) {
        if (spotifyId.isBlank()) return@withContext Result.NotFound
        val selectedProviders = MornyeExtensionHost.selected(context)
        if (selectedProviders.isEmpty()) return@withContext Result.NotFound
        val cacheDirectory = File(context.cacheDir, "mornye-flac").apply { mkdirs() }
        val key = sha256("$spotifyId:${if (preferHiRes) "hires" else "lossless"}:${selectedProviders.joinToString(",")}")
        val file = File(cacheDirectory, "$key.flac")
        val meta = File(cacheDirectory, "$key.json")
        if (isFlac(file)) {
            val provider = runCatching { JSONObject(meta.readText()).optString("provider") }
                .getOrNull().orEmpty().ifBlank { "Mornye" }
            return@withContext Result.Success(FlacTrack(Uri.fromFile(file).toString(), provider, bitDepth(file).toString()))
        }

        val resolved = runCatching {
            MornyeExtensionHost.downloadFlac(context, spotifyId, info, file, preferHiRes)
        }.onFailure { Log.w(TAG, "Mornye extension resolution failed", it) }.getOrNull()
            ?: return@withContext Result.NotFound
        runCatching { meta.writeText(JSONObject().put("provider", resolved.provider).toString()) }
        Result.Success(
            FlacTrack(
                url = Uri.fromFile(resolved.file).toString(),
                provider = resolved.provider,
                quality = resolved.bitDepth.toString(),
            ),
        )
    }

    private fun isFlac(file: File): Boolean = file.isFile && runCatching {
        FileInputStream(file).use { input ->
            input.readNBytes(4).contentEquals(byteArrayOf(0x66, 0x4c, 0x61, 0x43))
        }
    }.getOrDefault(false)

    private fun bitDepth(file: File): Int = runCatching {
        val header = FileInputStream(file).use { it.readNBytes(26) }
        if (header.size < 26) return@runCatching 16
        var packed = 0L
        for (i in 18..25) packed = (packed shl 8) or (header[i].toLong() and 0xff)
        (((packed ushr 36) and 0x1f) + 1).toInt().coerceIn(8, 32)
    }.getOrDefault(16)

    internal fun flacDurationSec(head: ByteArray): Int? {
        if (head.size < 26 || String(head, 0, 4, Charsets.US_ASCII) != "fLaC") return null
        var packed = 0L
        for (i in 18..25) packed = (packed shl 8) or (head[i].toLong() and 0xff)
        val sampleRate = (packed ushr 44).toInt()
        val totalSamples = packed and 0xFFFFFFFFFL
        if (sampleRate <= 0 || totalSamples <= 0) return null
        return (totalSamples / sampleRate).toInt()
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}
