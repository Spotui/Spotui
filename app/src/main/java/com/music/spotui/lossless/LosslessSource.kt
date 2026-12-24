package com.music.spotui.lossless

/** FLAC helpers shared by the lossless sources (Soulseek). */
object LosslessSource {
    data class TrackInfo(
        val title: String = "",
        val artist: String = "",
        val durationSec: Int = 0,
        val isrc: String = "",
    )

    internal fun flacDurationSec(head: ByteArray): Int? {
        if (head.size < 26 || String(head, 0, 4, Charsets.US_ASCII) != "fLaC") return null
        var packed = 0L
        for (i in 18..25) packed = (packed shl 8) or (head[i].toLong() and 0xff)
        val sampleRate = (packed ushr 44).toInt()
        val totalSamples = packed and 0xFFFFFFFFFL
        if (sampleRate <= 0 || totalSamples <= 0) return null
        return (totalSamples / sampleRate).toInt()
    }
}
