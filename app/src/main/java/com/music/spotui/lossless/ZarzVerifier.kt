package com.music.spotui.lossless

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Hands a gateway challenge to the UI (ZarzVerificationHost shows Cloudflare's
 * Turnstile page in a WebView) and waits for the grant it redirects to. One check
 * at a time; a dismissed or unanswered one pauses asking for a while, so lossless
 * quietly falls back to the other sources instead of nagging.
 */
object ZarzVerifier {
    private val _pending = MutableStateFlow<String?>(null)
    /** Challenge page the UI should show, or null. */
    val pending: StateFlow<String?> = _pending

    @Volatile private var answer: CompletableDeferred<String?>? = null
    @Volatile private var pausedUntil = 0L
    private const val WAIT_MS = 120_000L
    private const val PAUSE_MS = 30 * 60_000L

    /** Blocks until the user's WebView produces a grant (or null). Call off the main thread. */
    @Synchronized
    fun requestGrant(challengeUrl: String): String? {
        if (System.currentTimeMillis() < pausedUntil) return null
        val deferred = CompletableDeferred<String?>()
        answer = deferred
        _pending.value = challengeUrl
        val grant = runBlocking { withTimeoutOrNull(WAIT_MS) { deferred.await() } }
        _pending.value = null
        answer = null
        if (grant.isNullOrBlank()) { pausedUntil = System.currentTimeMillis() + PAUSE_MS; return null }
        return grant
    }

    /** A check the user asked for (Settings' Verify now) is never held back by the pause. */
    fun clearPause() { pausedUntil = 0L }

    /** From the UI: the grant, or null when the user closed the sheet. */
    fun deliver(grant: String?) {
        answer?.complete(grant)
    }
}
