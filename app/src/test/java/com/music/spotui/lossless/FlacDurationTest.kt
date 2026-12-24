package com.music.spotui.lossless

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

class FlacDurationTest {
    @Test
    fun flacLengthFromStreamInfo() {
        // First 42 bytes of a real FLAC (213.29 s, 44.1 kHz, 16-bit).
        val head = hex("664c614300000022100010000003c100390b0ac442f0008f86087f648bffadba15a95fc7b92725639f9d")
        assertEquals(213, LosslessSource.flacDurationSec(head))
        assertNull(LosslessSource.flacDurationSec(hex("000000186674797069736f6d")))
    }
}
