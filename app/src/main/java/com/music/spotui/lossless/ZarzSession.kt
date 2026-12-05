package com.music.spotui.lossless

import android.content.Context
import android.net.Uri
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Mornye's community gateway (api.zarz.moe/v2), ported from Mornye-Python's
 * signed_session_mobile: a session is bootstrapped, unlocked with a Cloudflare
 * Turnstile grant (see [ZarzVerifier]), refreshed before it expires, and every
 * request is signed with ZARZ-HMAC-V1. A session belongs to one extension
 * version, and the gateway only issues tickets for that extension's provider.
 */
class ZarzSession(private val context: Context, val config: Config) {

    data class Config(
        val baseUrl: String,
        val appVersion: String,
        val namespace: String = "zarz-v2",
        val platform: String = "extension",
        val scheme: String = "ZARZ-HMAC-V1",
        val headerPrefix: String = "X-Zarz-",
        val windowSeconds: Long = 300,
        val bootstrapPath: String = "/bootstrap",
        val challengePath: String = "/challenge",
        val exchangePath: String = "/session/exchange",
        val refreshPath: String? = "/session/refresh",
    )

    /** The gateway wants a new Turnstile check before it answers this session. */
    class VerifyRequired(message: String) : Exception(message)

    data class Response(val code: Int, val body: String) {
        val ok get() = code in 200..299
        fun json(): JSONObject = runCatching { JSONObject(body) }.getOrDefault(JSONObject())
    }

    private val prefs = context.getSharedPreferences("zarz_sessions", Context.MODE_PRIVATE)
    private val key = "${config.namespace}|${config.appVersion}"
    private var record: JSONObject = runCatching { JSONObject(prefs.getString(key, null) ?: "{}") }.getOrDefault(JSONObject())

    private val installId: String
        get() = record.optString("install_id").ifBlank {
            hex(ByteArray(16).also { SecureRandom().nextBytes(it) }).also { record.put("install_id", it); save() }
        }

    val authenticated: Boolean
        get() {
            if (record.optString("session_id").isBlank() || record.optString("session_secret").isBlank()) return false
            val exp = parseTime(record.optString("expires_at")) ?: return true
            return System.currentTimeMillis() < exp
        }

    /** When the session ends (epoch ms), or null without one. */
    val expiresAtMs: Long? get() = if (authenticated) parseTime(record.optString("expires_at")) else null

    private fun save() = prefs.edit().putString(key, record.toString()).apply()

    fun clear() {
        listOf("session_id", "session_secret", "expires_at", "refresh_after").forEach { record.remove(it) }
        save()
    }

    /**
     * A usable session, verifying through [verify] (challenge URL → grant, or null)
     * when there is none. Blocking; call off the main thread.
     */
    @Synchronized
    fun ensure(verify: (String) -> String?): Boolean {
        if (authenticated) { refreshIfDue(); return true }
        val boot = get(config.bootstrapPath, mapOf("install_id" to installId, "app_version" to config.appVersion))
        if (!boot.ok) { Log.w(TAG, "bootstrap HTTP ${boot.code}: ${boot.body.take(200)}"); return false }
        val data = boot.json()
        if (adopt(data)) return true
        val challengeId = data.optString("challenge_id").ifBlank { return false }
        val grant = verify(challengeUrl(challengeId)) ?: return false
        val exchange = postJson(
            config.exchangePath,
            JSONObject().put("grant", grant).put("install_id", installId)
                .put("app_version", config.appVersion).put("platform", config.platform),
            signed = false,
        )
        if (!exchange.ok) { Log.w(TAG, "exchange HTTP ${exchange.code}: ${exchange.body.take(200)}"); return false }
        return adopt(exchange.json())
    }

    /** Takes a session from a bootstrap/exchange/refresh answer, if it carries one. */
    private fun adopt(data: JSONObject): Boolean {
        val id = data.optString("session_id"); val secret = data.optString("session_secret")
        if (id.isBlank() || secret.isBlank()) return false
        record.put("session_id", id).put("session_secret", secret)
            .put("expires_at", data.optString("expires_at"))
            .put("refresh_after", data.optString("refresh_after"))
        save()
        return true
    }

    /** The page that runs Turnstile and then redirects to [CALLBACK] with ?grant=. */
    fun challengeUrl(challengeId: String): String {
        val cb = Uri.parse(CALLBACK).buildUpon()
            .appendQueryParameter("cb_version", "v2grant")
            .appendQueryParameter("state", config.namespace).build().toString()
        return Uri.parse(config.baseUrl + config.challengePath).buildUpon()
            .appendQueryParameter("id", challengeId).appendQueryParameter("cb", cb).build().toString()
    }

    private fun refreshIfDue() {
        val path = config.refreshPath ?: return
        val due = parseTime(record.optString("refresh_after"))
            ?: parseTime(record.optString("expires_at"))?.minus(3_600_000) ?: return
        if (System.currentTimeMillis() < due) return
        // A failed refresh leaves the session valid until it expires.
        val r = runCatching { postJson(path, JSONObject().put("install_id", installId), signed = true) }.getOrNull()
        if (r != null && r.ok) adopt(r.json()) else Log.w(TAG, "refresh failed: ${r?.code}")
    }

    /** Signed POST; a gateway 401/428 drops the session and throws [VerifyRequired]. */
    fun post(path: String, body: JSONObject, extraHeaders: Map<String, String> = emptyMap()): Response {
        if (!authenticated) throw VerifyRequired("no session")
        val r = postJson(path, body, signed = true, extraHeaders = extraHeaders)
        if (r.code == 401 || r.code == 428) {
            val j = r.json()
            // Only the gateway's own refusal means our session is dead; one the provider
            // forwarded (no subscription, region) says nothing about it.
            if (j.optString("origin") != "provider") {
                clear()
                throw VerifyRequired(j.optString("code").ifBlank { "HTTP ${r.code}" })
            }
        }
        return r
    }

    /** A single-use download ticket for sha256("provider:type:resource"). */
    fun ticket(provider: String, resource: String, type: String = "track"): String {
        val hash = hex(MessageDigest.getInstance("SHA-256").digest("$provider:$type:${resource.lowercase()}".toByteArray()))
        val r = post("/tickets", JSONObject().put("capability", "download_ticket").put("provider", provider).put("resource_hash", hash))
        if (!r.ok) throw IllegalStateException("ticket HTTP ${r.code}: ${r.body.take(200)}")
        return r.json().optString("ticket_id").ifBlank { r.json().optString("ticket") }
            .ifBlank { throw IllegalStateException("ticket missing in answer") }
    }

    private fun get(path: String, query: Map<String, String>): Response {
        val url = Uri.parse(config.baseUrl + path).buildUpon().apply { query.forEach { (k, v) -> appendQueryParameter(k, v) } }.build()
        return execute(Request.Builder().url(url.toString()).get().headers(baseHeaders()).build())
    }

    private fun postJson(path: String, body: JSONObject, signed: Boolean, extraHeaders: Map<String, String> = emptyMap()): Response {
        val bytes = body.toString().toByteArray() // JSONObject writes compact JSON, as the signature needs
        val builder = Request.Builder().url(config.baseUrl + path)
            .post(bytes.toRequestBody("application/json".toMediaType())).headers(baseHeaders())
        if (signed) sign("POST", path, bytes).forEach { (k, v) -> builder.header(k, v) }
        extraHeaders.forEach { (k, v) -> builder.header(k, v) }
        return execute(builder.build())
    }

    private fun baseHeaders() = okhttp3.Headers.Builder()
        .add("Accept", "application/json")
        .add("User-Agent", "SpotiFLAC-Mobile/${config.appVersion}")
        .build()

    private fun execute(request: Request): Response =
        http.newCall(request).execute().use { Response(it.code, it.body?.string().orEmpty()) }

    /** ZARZ-HMAC-V1 headers. [nowMs] and [nonce] are fixed only by tests. */
    internal fun sign(method: String, path: String, body: ByteArray, nowMs: Long = System.currentTimeMillis(), nonce: String = randomHex(12)): Map<String, String> =
        signHeaders(config, record.optString("session_id"), record.optString("session_secret"), method, path, body, nowMs, nonce)

    companion object {
        private const val TAG = "ZarzSession"

        /** Where the challenge page sends the grant; the verifier's WebView catches it. */
        const val CALLBACK = "http://127.0.0.1/spotui-grant"

        private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()

        internal fun signHeaders(
            c: Config, sessionId: String, secret: String, method: String, path: String,
            body: ByteArray, nowMs: Long, nonce: String,
        ): Map<String, String> {
            val ts = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(nowMs))
            val bodyHash = hex(MessageDigest.getInstance("SHA-256").digest(body))
            val window = nowMs / 1000 / c.windowSeconds
            // The rolling key is the base64url *text* of the first HMAC, used as the second key.
            val rolling = b64url(hmac(secret.toByteArray(), "$window:$sessionId".toByteArray()))
            val signedPath = java.net.URI(c.baseUrl + path).rawPath.orEmpty()
            val input = listOf(c.scheme, method, signedPath, "", bodyHash, ts, nonce, sessionId, c.appVersion, c.platform).joinToString("\n")
            val p = c.headerPrefix
            return mapOf(
                "${p}Session" to sessionId,
                "${p}Timestamp" to ts,
                "${p}Nonce" to nonce,
                "${p}Body-Sha256" to bodyHash,
                "${p}Signature" to b64url(hmac(rolling.toByteArray(), input.toByteArray())),
                "${p}App-Version" to c.appVersion,
                "${p}Platform" to c.platform,
            )
        }

        private fun hmac(key: ByteArray, msg: ByteArray): ByteArray =
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(msg)

        private fun b64url(b: ByteArray) = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(b)

        internal fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

        private fun randomHex(n: Int) = hex(ByteArray(n).also { SecureRandom().nextBytes(it) })

        private fun parseTime(s: String): Long? = if (s.isBlank()) null else runCatching {
            java.time.Instant.parse(s).toEpochMilli()
        }.getOrNull()
    }
}
