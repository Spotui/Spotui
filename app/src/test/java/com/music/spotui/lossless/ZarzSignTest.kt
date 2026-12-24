package com.music.spotui.lossless

import org.junit.Assert.assertEquals
import org.junit.Test

class ZarzSignTest {
    /** Same inputs as Mornye-Python's signed_session_mobile._sign_headers; expected values computed there. */
    @Test
    fun signatureMatchesMornyePython() {
        val config = ZarzSession.Config(baseUrl = "https://api.zarz.moe/v2", appVersion = "tidal-web@1.2.5")
        val body = """{"capability":"download_ticket","provider":"tid","resource_hash":"x"}""".toByteArray()
        val h = ZarzSession.signHeaders(
            config, "sess_abc", "test-secret-123", "POST", "/tickets", body,
            nowMs = 1764870000123, nonce = "00112233445566778899aabb",
        )
        assertEquals("2025-12-04T17:40:00.123Z", h["X-Zarz-Timestamp"])
        assertEquals("-p3ax6Wa2JJbPGYZ6PCUfCd0R40mj-RgzrnXxvZYYMw", h["X-Zarz-Signature"])
        assertEquals("tidal-web@1.2.5", h["X-Zarz-App-Version"])
        assertEquals("extension", h["X-Zarz-Platform"])
    }
}
