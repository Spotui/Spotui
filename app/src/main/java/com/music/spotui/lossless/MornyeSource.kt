package com.music.spotui.lossless

import android.content.Context
import android.util.Log
import com.music.spotui.soulseek.SoulseekSource
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * Lossless FLAC from TIDAL and Qobuz through Mornye's community gateway, ported
 * from Mornye-Python and its tidal-web / qobuz-web extensions. The track is found
 * by ISRC on the services' public APIs; the gateway hands out a one-time ticket
 * and the stream. TIDAL's FLAC-in-MP4 segments are unpacked to a plain .flac.
 */
object MornyeSource {
    private const val TAG = "MornyeSource"
    private const val REGISTRY = "https://raw.githubusercontent.com/mornyeapp/Mornye-Extension/main/registry.json"
    private const val CONFIG_TTL_MS = 24 * 3_600_000L
    private const val CACHE_LIMIT_BYTES = 1L shl 30

    data class Result(val file: File, val provider: String)

    /** What the last lookup did, for Settings. */
    @Volatile var lastStatus: String = "Not used yet"
        private set

    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    private val locks = ConcurrentHashMap<String, Any>()
    private val sessions = ConcurrentHashMap<String, ZarzSession>()

    // ── Config: read from the official extension packages, defaults otherwise ──

    private data class Conf(
        val tidal: ZarzSession.Config,
        val qobuz: ZarzSession.Config,
        val tidalToken: String,
        val qobuzAppId: String,
        val tidalDl: String,
        val qobuzDl: String,
    )

    private val defaults = Conf(
        tidal = ZarzSession.Config("https://api.zarz.moe/v2", "tidal-web@1.2.5"),
        qobuz = ZarzSession.Config("https://api.zarz.moe/v2", "qobuz-web@1.2.21"),
        tidalToken = "CzET4vdadNUFQ5JU",
        qobuzAppId = "712109809",
        tidalDl = "/dl/tid",
        qobuzDl = "/dl/qbz",
    )

    @Volatile private var conf: Conf? = null

    private fun config(context: Context): Conf {
        conf?.let { return it }
        val prefs = context.getSharedPreferences("mornye_config", Context.MODE_PRIVATE)
        val stored = prefs.getString("conf", null)?.let { runCatching { parseConf(JSONObject(it)) }.getOrNull() }
        val fresh = System.currentTimeMillis() - prefs.getLong("fetched_at", 0) < CONFIG_TTL_MS
        val result = if (stored != null && fresh) stored else runCatching { fetchConf() }
            .onSuccess { prefs.edit().putString("conf", it.second.toString()).putLong("fetched_at", System.currentTimeMillis()).apply() }
            .onFailure { Log.w(TAG, "extension config refresh failed: ${it.message}") }
            .getOrNull()?.first ?: stored ?: defaults
        conf = result
        return result
    }

    /** Settings from the registry's tidal-web and qobuz-web packages (checksums verified). */
    private fun fetchConf(): Pair<Conf, JSONObject> {
        val registry = JSONObject(getText(REGISTRY)).getJSONArray("extensions")
        fun pkg(id: String): Map<String, String> {
            val entry = (0 until registry.length()).map { registry.getJSONObject(it) }.first { it.optString("id") == id }
            val bytes = getBytes(entry.getString("download_url"))
            val sha = ZarzSession.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
            check(sha.equals(entry.optString("sha256"), true)) { "checksum mismatch for $id" }
            val files = HashMap<String, String>()
            ZipInputStream(bytes.inputStream()).use { zip ->
                generateSequence { zip.nextEntry }.forEach { e ->
                    if (e.name == "manifest.json" || e.name == "index.js") files[e.name] = zip.readBytes().decodeToString()
                }
            }
            return files
        }
        val tidal = pkg("tidal-web"); val qobuz = pkg("qobuz-web")
        val tidalManifest = JSONObject(tidal.getValue("manifest.json"))
        val qobuzManifest = JSONObject(qobuz.getValue("manifest.json"))
        fun setting(m: JSONObject, key: String): String? = m.optJSONArray("settings")?.let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.optString("key") == key }?.optString("default")
        }?.takeIf { it.isNotBlank() }
        val json = JSONObject()
            .put("tidal", tidalManifest.getJSONObject("signedSession"))
            .put("qobuz", qobuzManifest.getJSONObject("signedSession"))
            .put("tidalToken", setting(tidalManifest, "publicToken") ?: defaults.tidalToken)
            .put("qobuzAppId", Regex("previewAppID:\\s*\"(\\d+)\"").find(qobuz["index.js"].orEmpty())?.groupValues?.get(1) ?: defaults.qobuzAppId)
            .put("tidalDl", Regex("downloadAPIURL:\\s*\"(/[^\"]+)\"").find(tidal["index.js"].orEmpty())?.groupValues?.get(1) ?: defaults.tidalDl)
            .put("qobuzDl", Regex("name:\\s*\"zarz-v2\",\\s*url:\\s*\"(/[^\"]+)\"").find(qobuz["index.js"].orEmpty())?.groupValues?.get(1) ?: defaults.qobuzDl)
        return parseConf(json) to json
    }

    private fun parseConf(j: JSONObject): Conf {
        fun session(s: JSONObject, fallback: ZarzSession.Config): ZarzSession.Config {
            val ep = s.optJSONObject("endpoints") ?: JSONObject()
            return ZarzSession.Config(
                baseUrl = s.optString("baseUrl").ifBlank { fallback.baseUrl },
                appVersion = s.optString("appVersion").ifBlank { fallback.appVersion },
                namespace = s.optString("namespace").ifBlank { fallback.namespace },
                platform = s.optString("platform").ifBlank { fallback.platform },
                scheme = s.optString("schemeLabel").ifBlank { fallback.scheme },
                headerPrefix = s.optString("headerPrefix").ifBlank { fallback.headerPrefix },
                windowSeconds = s.optLong("timeWindowSeconds", fallback.windowSeconds),
                bootstrapPath = ep.optString("bootstrap").ifBlank { fallback.bootstrapPath },
                challengePath = ep.optString("challenge").ifBlank { fallback.challengePath },
                exchangePath = ep.optString("exchange").ifBlank { fallback.exchangePath },
                refreshPath = ep.optString("refresh").ifBlank { null },
            )
        }
        return Conf(
            tidal = session(j.getJSONObject("tidal"), defaults.tidal),
            qobuz = session(j.getJSONObject("qobuz"), defaults.qobuz),
            tidalToken = j.optString("tidalToken").ifBlank { defaults.tidalToken },
            qobuzAppId = j.optString("qobuzAppId").ifBlank { defaults.qobuzAppId },
            tidalDl = j.optString("tidalDl").ifBlank { defaults.tidalDl },
            qobuzDl = j.optString("qobuzDl").ifBlank { defaults.qobuzDl },
        )
    }

    private fun session(context: Context, c: ZarzSession.Config) =
        sessions.getOrPut(c.appVersion) { ZarzSession(context.applicationContext, c) }

    /** Set when the last lookup stopped at the human check, for an honest status. */
    @Volatile private var verifyFailed = false

    /** [block] with a working session: verifies when needed, once more if the gateway asks again. */
    private fun <T> withSession(s: ZarzSession, block: () -> T): T? {
        repeat(2) {
            if (!s.ensure { url -> ZarzVerifier.requestGrant(url) }) { verifyFailed = true; return null }
            try { return block() } catch (e: ZarzSession.VerifyRequired) { Log.d(TAG, "verification asked again: ${e.message}") }
        }
        return null
    }

    // ── Public API ──

    /** Whether Tidal (the first source tried) has a live session, so no check is due. */
    fun isVerified(context: Context): Boolean = session(context, (conf ?: defaults).tidal).authenticated

    /** "Tidal: verified until 22:39 · Qobuz: needs a check", for Settings. */
    fun sessionSummary(context: Context): String {
        val c = conf ?: defaults // no network here: the config loads on first use
        val fmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
        return listOf("Tidal" to c.tidal, "Qobuz" to c.qobuz).joinToString(" · ") { (name, cfg) ->
            val until = session(context, cfg).expiresAtMs
            if (until != null) "$name: verified until ${fmt.format(java.util.Date(until))}" else "$name: needs a check"
        }
    }

    /** Settings' Verify now: runs the check for Tidal and Qobuz up front. Blocking. */
    fun verifyNow(context: Context): String {
        ZarzVerifier.clearPause()
        val c = config(context)
        val results = listOf("Tidal" to c.tidal, "Qobuz" to c.qobuz).map { (name, cfg) ->
            val ok = runCatching { session(context, cfg).ensure { url -> ZarzVerifier.requestGrant(url) } }
                .onFailure { Log.w(TAG, "$name verification failed: ${it.message}") }.getOrDefault(false)
            ZarzVerifier.clearPause() // a skipped first check must not cancel the second
            "$name ${if (ok) "ready" else "not verified"}"
        }
        return results.joinToString(", ").also { lastStatus = it }
    }

    fun cached(context: Context, key: String): Result? {
        val dir = File(context.cacheDir, "mornye")
        val file = File(dir, "$key.flac").takeIf { it.length() > 0 } ?: return null
        val provider = File(dir, "$key.src").takeIf { it.exists() }?.readText()?.trim().orEmpty().ifBlank { "Tidal" }
        return Result(file, provider)
    }

    /** Cached or freshly fetched FLAC (Tidal, then Qobuz), or null. Blocking. */
    fun flac(context: Context, key: String, info: LosslessSource.TrackInfo, wanted: () -> Boolean = { true }): Result? =
        synchronized(locks.getOrPut(key) { Any() }) { fetchLocked(context, key, info, wanted) }

    private fun fetchLocked(context: Context, key: String, info: LosslessSource.TrackInfo, wanted: () -> Boolean): Result? {
        cached(context, key)?.let { return it }
        if (!wanted() || info.title.isBlank()) return null
        val c = config(context)
        verifyFailed = false
        val attempts = listOf<Pair<String, () -> ByteArray?>>(
            "Tidal" to { if (info.isrc.isBlank()) null else tidalId(c, info)?.let { id -> withSession(session(context, c.tidal)) { tidalFlac(c, session(context, c.tidal), id, wanted) } } },
            "Qobuz" to { qobuzId(c, info)?.let { id -> withSession(session(context, c.qobuz)) { qobuzFlac(c, session(context, c.qobuz), id) } } },
        )
        val errors = ArrayList<String>()
        for ((provider, fetch) in attempts) {
            if (!wanted()) return null
            val bytes = try { fetch() } catch (e: Exception) { errors += "$provider: ${e.message}"; null } ?: continue
            if (!isRightTrack(bytes, info.durationSec)) { errors += "$provider: not the full track"; continue }
            val dir = File(context.cacheDir, "mornye").apply { mkdirs() }
            val part = File(dir, "$key.part").apply { writeBytes(bytes) }
            val file = File(dir, "$key.flac")
            if (!part.renameTo(file)) { part.delete(); continue }
            File(dir, "$key.src").writeText(provider)
            trimCache(dir)
            lastStatus = "Got FLAC from $provider: ${info.title}"
            return Result(file, provider)
        }
        if (wanted()) lastStatus = if (verifyFailed) "Human check not completed, using other sources for now" else if (errors.isEmpty()) "Not on Tidal or Qobuz: ${info.title}" else "No FLAC for ${info.title} (${errors.joinToString("; ").take(160)})"
        return null
    }

    // ── TIDAL ──

    private fun tidalId(c: Conf, info: LosslessSource.TrackInfo): String? {
        val j = JSONObject(getText("https://tidal.com/v1/tracks?isrc=${enc(info.isrc)}&countryCode=US", mapOf("x-tidal-token" to c.tidalToken)))
        val items = j.optJSONArray("items") ?: return null
        val tracks = (0 until items.length()).map { items.getJSONObject(it) }.filter { it.optBoolean("streamReady", true) }
        return (tracks.firstOrNull { durationOk(it.optInt("duration"), info.durationSec) } ?: tracks.firstOrNull())?.optString("id")
    }

    private fun tidalFlac(c: Conf, s: ZarzSession, id: String, wanted: () -> Boolean): ByteArray? {
        val ticket = s.ticket("tid", id)
        val r = s.post(c.tidalDl, JSONObject().put("id", id).put("quality", "LOSSLESS"), mapOf("X-Zarz-Ticket" to ticket))
        check(r.ok) { "HTTP ${r.code} ${r.body.take(120)}" }
        val j = r.json()
        val data = j.optJSONObject("data") ?: JSONObject()
        if (data.optString("assetPresentation").equals("PREVIEW", true) || j.optString("trackPresentation").equals("PREVIEW", true)) return null
        // Two answer shapes: the manifest inline (base64), or a link to it.
        val manifest = data.optString("manifest").takeIf { it.isNotBlank() }
            ?.let { String(java.util.Base64.getDecoder().decode(it)) }
            ?: j.optString("mpdUri").takeIf { it.isNotBlank() }?.let { getText(it) }
            ?: error("no manifest in answer")
        if (manifest.trimStart().startsWith("{")) {
            val url = JSONObject(manifest).getJSONArray("urls").getString(0)
            val bytes = getBytes(url)
            return if (bytes.startsWith("fLaC")) bytes else FlacMp4.toFlac(bytes)
        }
        val init = Regex("initialization=\"([^\"]+)\"").find(manifest)?.groupValues?.get(1)?.replace("&amp;", "&") ?: error("no init segment")
        val media = Regex("media=\"([^\"]+)\"").find(manifest)?.groupValues?.get(1)?.replace("&amp;", "&") ?: error("no media template")
        val count = Regex("<S\\s+[^>]*d=\"\\d+\"(?:\\s+r=\"(-?\\d+)\")?").findAll(manifest)
            .sumOf { (it.groupValues[1].toIntOrNull()?.coerceAtLeast(0) ?: 0) + 1 }
        check(count > 0) { "no segments" }
        val mp4 = ByteArrayOutputStream()
        mp4.write(getBytes(init))
        for (i in 1..count) {
            if (!wanted()) return null
            mp4.write(getBytes(media.replace("\$Number\$", i.toString())))
        }
        return FlacMp4.toFlac(mp4.toByteArray())
    }

    // ── Qobuz ──

    private fun qobuzId(c: Conf, info: LosslessSource.TrackInfo): String? {
        fun search(q: String) = JSONObject(getText("https://www.qobuz.com/api.json/0.2/track/search?query=${enc(q)}&limit=10&app_id=${c.qobuzAppId}"))
            .optJSONObject("tracks")?.optJSONArray("items")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
            .filter { it.optBoolean("streamable", true) && durationOk(it.optInt("duration"), info.durationSec) }
        if (info.isrc.isNotBlank()) search(info.isrc).firstOrNull { it.optString("isrc").equals(info.isrc, true) }?.let { return it.optString("id") }
        fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        return search("${info.artist} ${info.title}").firstOrNull {
            norm(it.optString("title")).contains(norm(info.title.substringBefore(" ("))) &&
                norm(it.optJSONObject("performer")?.optString("name").orEmpty()).contains(norm(info.artist))
        }?.optString("id")
    }

    private fun qobuzFlac(c: Conf, s: ZarzSession, id: String): ByteArray? {
        val trackUrl = "https://open.qobuz.com/track/$id"
        // The gateway hashes the body's url, so the ticket is minted for the url too.
        val ticket = s.ticket("qbz", trackUrl)
        val r = s.post(
            c.qobuzDl,
            JSONObject().put("quality", "cd").put("upload_to_r2", false).put("id", id).put("type", "track").put("url", trackUrl),
            mapOf("X-Zarz-Ticket" to ticket),
        )
        check(r.ok) { "HTTP ${r.code} ${r.body.take(120)}" }
        val j = r.json(); val n = j.optJSONObject("data") ?: JSONObject()
        val link = listOf(j, n).flatMap { o -> listOf("download_url", "url", "link").map { o.optString(it) } }.firstOrNull { it.startsWith("http") }
            ?: error("no link in answer")
        return getBytes(link)
    }

    // ── Helpers ──

    private fun durationOk(found: Int, expected: Int) = expected <= 0 || found <= 0 || kotlin.math.abs(found - expected) <= 5

    /** A real FLAC of the expected length (catches 30 s previews and wrong uploads). */
    private fun isRightTrack(bytes: ByteArray, expectedSec: Int): Boolean {
        val seconds = SoulseekSource.flacLengthSec(bytes.copyOf(minOf(bytes.size, 64 * 1024))) ?: return false
        return expectedSec <= 0 || kotlin.math.abs(seconds - expectedSec) <= 5
    }

    private fun ByteArray.startsWith(magic: String) = size >= 4 && String(this, 0, 4, Charsets.ISO_8859_1) == magic

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun getBytes(url: String, headers: Map<String, String> = emptyMap()): ByteArray =
        http.newCall(Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()).execute().use {
            check(it.isSuccessful) { "HTTP ${it.code} for ${url.substringBefore('?').take(80)}" }
            it.body!!.bytes()
        }

    private fun getText(url: String, headers: Map<String, String> = emptyMap()) = getBytes(url, headers).decodeToString()

    private fun trimCache(dir: File) {
        val files = dir.listFiles { f -> f.extension == "flac" }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= CACHE_LIMIT_BYTES) break
            total -= f.length(); f.delete(); File(dir, f.nameWithoutExtension + ".src").delete()
        }
    }
}
