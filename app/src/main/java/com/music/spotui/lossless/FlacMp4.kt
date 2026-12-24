package com.music.spotui.lossless

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * TIDAL serves FLAC inside fragmented MP4 (DASH segments). A plain .flac is the
 * "fLaC" marker, the FLAC metadata blocks the MP4 keeps in its dfLa box, then
 * every frame: the mdat payloads in order. Checked against ffmpeg on a real stream.
 */
object FlacMp4 {
    private class Box(val type: String, val start: Int, val end: Int)

    private fun boxes(b: ByteArray, from: Int, to: Int): List<Box> {
        val out = ArrayList<Box>()
        var p = from
        val buf = ByteBuffer.wrap(b)
        while (p + 8 <= to) {
            var size = buf.getInt(p).toLong() and 0xFFFFFFFFL
            val type = String(b, p + 4, 4, Charsets.ISO_8859_1)
            var header = 8
            if (size == 1L) { size = buf.getLong(p + 8); header = 16 }
            if (size == 0L) size = (to - p).toLong()
            if (size < header || p + size > to) break
            out += Box(type, p + header, (p + size).toInt())
            p += size.toInt()
        }
        return out
    }

    /** Payload bytes to skip before child boxes: stsd's count, and the audio sample entry. */
    private val childOffset = mapOf("stsd" to 8, "fLaC" to 28)

    private fun find(b: ByteArray, path: List<String>, from: Int, to: Int): Box? {
        for (box in boxes(b, from, to)) {
            if (box.type != path[0]) continue
            if (path.size == 1) return box
            find(b, path.drop(1), box.start + (childOffset[box.type] ?: 0), box.end)?.let { return it }
        }
        return null
    }

    /** The FLAC file inside [mp4], or null when it isn't FLAC-in-MP4. */
    fun toFlac(mp4: ByteArray): ByteArray? {
        val dfla = find(mp4, listOf("moov", "trak", "mdia", "minf", "stbl", "stsd", "fLaC", "dfLa"), 0, mp4.size) ?: return null
        val out = ByteArrayOutputStream(mp4.size)
        out.write("fLaC".toByteArray())
        out.write(mp4, dfla.start + 4, dfla.end - dfla.start - 4) // after the FullBox version/flags
        boxes(mp4, 0, mp4.size).filter { it.type == "mdat" }.forEach { out.write(mp4, it.start, it.end - it.start) }
        return out.toByteArray()
    }
}
