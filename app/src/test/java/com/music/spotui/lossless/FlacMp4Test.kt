package com.music.spotui.lossless

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

class FlacMp4Test {
    private fun box(type: String, vararg payload: ByteArray): ByteArray {
        val body = payload.fold(ByteArray(0)) { a, b -> a + b }
        return ByteBuffer.allocate(8).putInt(8 + body.size).put(type.toByteArray()).array() + body
    }

    @Test
    fun fragmentedMp4BecomesFlac() {
        val meta = byteArrayOf(0x80.toByte(), 0, 0, 2, 9, 9) // last STREAMINFO-ish block
        val frames1 = byteArrayOf(0xFF.toByte(), 0xF8.toByte(), 1, 2)
        val frames2 = byteArrayOf(0xFF.toByte(), 0xF8.toByte(), 3, 4)
        val dfla = box("dfLa", ByteArray(4), meta)
        val sampleEntry = box("fLaC", ByteArray(28), dfla)
        val stsd = box("stsd", ByteArray(8), sampleEntry)
        val moov = box("moov", box("trak", box("mdia", box("minf", box("stbl", stsd)))))
        val mp4 = ByteArrayOutputStream().apply {
            write(box("ftyp", "iso8".toByteArray()))
            write(moov)
            write(box("moof", ByteArray(4))); write(box("mdat", frames1))
            write(box("moof", ByteArray(4))); write(box("mdat", frames2))
        }.toByteArray()
        assertArrayEquals("fLaC".toByteArray() + meta + frames1 + frames2, FlacMp4.toFlac(mp4))
    }

    @Test
    fun notFlacInMp4() {
        assertNull(FlacMp4.toFlac(box("ftyp", ByteArray(4))))
    }
}
