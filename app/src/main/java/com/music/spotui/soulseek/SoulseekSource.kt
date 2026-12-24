package com.music.spotui.soulseek

import android.content.Context
import android.util.Log
import com.music.spotui.data.preferences.resetSoulseekCredentials
import com.music.spotui.data.preferences.soulseekCredentials
import com.music.spotui.lossless.LosslessSource
import java.io.File

/**
 * Last-resort lossless source: finds the track as FLAC on Soulseek (P2P), fetches it
 * into a cache and hands back the file. Peers are slow or queued at times, so the
 * player only uses this as a background upgrade while another stream plays.
 */
object SoulseekSource {
    private const val TAG = "SoulseekSource"
    private const val CACHE_LIMIT_BYTES = 1L shl 30 // 1 GB of cached FLACs

    /** What the last fetch did, for Settings: failures were silent before. */
    @Volatile var lastStatus: String = "Not used yet"
        private set

    /** Already-fetched FLAC for the track, or null. Cheap: no network. */
    fun cached(context: Context, cacheKey: String): File? =
        File(File(context.cacheDir, "slsk"), "$cacheKey.flac").takeIf { it.length() > 0 }

    // One fetch per song at a time. Playback and a download of the same song both wrote
    // <key>.flacpart and deleted it on a failed peer, wiping the other's transfer: every
    // peer then looked wrong and the download fell back to m4a.
    private val songLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    /** Cached or freshly fetched FLAC for the track, or null. Blocking: IO only. */
    fun flac(
        context: Context, cacheKey: String, title: String, artist: String, durationSec: Int,
        // Checked between steps: a skipped song stops fetching and frees the client.
        wanted: () -> Boolean = { true },
    ): File? = synchronized(songLocks.getOrPut(cacheKey) { Any() }) {
        fetchLocked(context, cacheKey, title, artist, durationSec, wanted)
    }

    private fun fetchLocked(
        context: Context, cacheKey: String, title: String, artist: String, durationSec: Int,
        wanted: () -> Boolean,
    ): File? {
        val dir = File(context.cacheDir, "slsk").apply { mkdirs() }
        val file = File(dir, "$cacheKey.flac")
        if (file.length() > 0) return file.also { it.setLastModified(System.currentTimeMillis()) }
        if (!wanted()) return null
        if (!login(context)) {
            lastStatus = "Can't log in: ${SoulseekClient.lastError ?: "unknown error"}"
            return null
        }
        fun clean(s: String) = s.replace(Regex("""[^\p{L}\p{Nd}\s]"""), " ").replace(Regex("""\s+"""), " ").trim()
        val artistWords = clean(artist.substringBefore(","))
        val query = "$artistWords ${clean(baseTitle(title))}"
        // Peers answer by connecting to us; from behind NAT that takes a while.
        var results = SoulseekClient.search(query, windowMs = 10_000)
        var candidates = ranked(results, title, artist, durationSec)
        if (candidates.isEmpty() && wanted()) {
            // The server bans phrases (e.g. "Kendrick Lamar": 0 results) and peers ignore
            // searches containing them. "*endrick *amar" matches the same files.
            val wildQuery = "${wildcardWords(artistWords)} ${clean(baseTitle(title))}"
            if (wildQuery != query) {
                results = SoulseekClient.search(wildQuery, windowMs = 10_000)
                candidates = ranked(results, title, artist, durationSec)
            }
        }
        if (candidates.isEmpty()) {
            Log.d(TAG, "no matching FLAC for \"$query\" (${results.size} results, ${results.count { it.isFlac }} FLAC)")
            if (wanted()) lastStatus = "No matching FLAC for \"$query\" (${results.size} results)"
            return null
        }
        // Peers often refuse (queue full, they don't upload to accounts sharing nothing),
        // so try the next ones instead of giving up on the first "no".
        val part = File(dir, "$cacheKey.flacpart")
        val deadline = System.currentTimeMillis() + 150_000
        for (c in candidates.distinctBy { it.username }.take(4)) {
            val left = deadline - System.currentTimeMillis()
            if (left < 10_000 || !wanted()) break
            val fetched = SoulseekClient.download(c, part, timeoutMs = minOf(90_000, left), cancelled = { !wanted() })
            when {
                !fetched -> Log.d(TAG, "fetch from ${c.username} failed: ${SoulseekClient.lastError ?: "timed out"}")
                !isRightTrack(part, durationSec) -> Log.d(TAG, "${c.username}: not the expected FLAC, skipped")
                part.renameTo(file) -> {
                    Log.d(TAG, "FLAC from ${c.username}: ${c.displayName}")
                    lastStatus = "Got FLAC: ${c.displayName}"
                    trimCache(dir)
                    return file
                }
            }
            part.delete()
        }
        if (wanted()) lastStatus = "Found \"$query\" but no peer delivered it: ${SoulseekClient.lastError ?: "timed out"}"
        return null
    }

    private fun login(context: Context): Boolean {
        val (user, pass) = soulseekCredentials(context)
        if (SoulseekClient.ensureLoggedIn(user, pass)) return true
        // Name taken by someone else (or rejected): make a fresh account once.
        if (SoulseekClient.lastError?.contains("INVALID", ignoreCase = true) == true) {
            resetSoulseekCredentials(context)
            val (u2, p2) = soulseekCredentials(context)
            return SoulseekClient.ensureLoggedIn(u2, p2)
        }
        return false
    }

    // Spotify titles carry extras files rarely have: "(feat. X & Y)", "[Radio Edit]",
    // " - 2013 Remaster". Searching for every word of those finds nothing.
    internal fun baseTitle(title: String): String =
        title.substringBefore(" - ").replace(Regex("""\s*[(\[][^)\]]*[)\]]"""), "").trim().ifEmpty { title }

    /** "Kendrick Lamar" → "*endrick *amar": Soulseek's partial-word match, dodging banned phrases. */
    internal fun wildcardWords(words: String): String =
        words.split(' ').joinToString(" ") { if (it.length >= 3) "*" + it.drop(1) else it }

    private val otherVersion =Regex("""\b(live|remix|instrumental|karaoke|acoustic|cover|sped|slowed|nightcore)\b""")

    /**
     * Same song only: a FLAC whose file name holds the title and whose path holds the
     * artist, no live/remix/... unless the title says so, and a length within 5 s when
     * both are known. Best peer among those.
     */
    internal fun pick(files: List<SlskFile>, title: String, artist: String, durationSec: Int): SlskFile? =
        ranked(files, title, artist, durationSec).firstOrNull()

    /** Matching files, best first (see [pick]). */
    internal fun ranked(files: List<SlskFile>, title: String, artist: String, durationSec: Int): List<SlskFile> {
        fun key(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        val wantTitle = key(baseTitle(title))
        val wantArtist = key(artist.substringBefore(","))
        if (wantTitle.isEmpty() || wantArtist.isEmpty()) return emptyList()
        val titleLower = title.lowercase()
        return files.filter { f ->
            val name = f.displayName.lowercase()
            f.isFlac && f.size > 0 &&
                key(name).contains(wantTitle) &&
                key(f.filename).contains(wantArtist) &&
                otherVersion.findAll(name).all { titleLower.contains(it.value) } &&
                (durationSec <= 0 || f.durationSec <= 0 || kotlin.math.abs(f.durationSec - durationSec) <= 5)
        }.sortedWith(
            // CD quality (~40 MB) before hi-res (a 24/96 copy was 133 MB), then the best peer.
            compareByDescending<SlskFile> { it.slotsFree }
                .thenByDescending { it.bitDepth <= 16 && it.sampleRate <= 48_000 }
                .thenByDescending { it.score() },
        )
    }

    /** A real FLAC of the expected length, not a sample or a wrong upload. */
    private fun isRightTrack(file: File, durationSec: Int): Boolean {
        val seconds = runCatching { file.inputStream().use { flacLengthSec(it.readNBytes(64 * 1024)) } }.getOrNull()
        val ok = seconds != null && (durationSec <= 0 || kotlin.math.abs(seconds - durationSec) <= 5)
        if (!ok) Log.d(TAG, "${file.name}: length ${seconds ?: "unreadable"}s, expected ${durationSec}s")
        return ok
    }

    /**
     * Length from a FLAC's STREAMINFO. Shared files often start with an ID3v2 tag
     * (artist/title/cover), which puts "fLaC" after it rather than at byte 0.
     */
    internal fun flacLengthSec(head: ByteArray): Int? {
        var start = 0
        if (head.size >= 10 && head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()) {
            // Tag size: 4 "syncsafe" bytes (7 bits each), plus the 10-byte header and an optional footer.
            val size = (0..3).fold(0) { acc, i -> (acc shl 7) or (head[6 + i].toInt() and 0x7F) }
            start = 10 + size + (if (head[5].toInt() and 0x10 != 0) 10 else 0)
        }
        if (start + 42 > head.size) return null
        return LosslessSource.flacDurationSec(head.copyOfRange(start, start + 42))
    }

    /** Keep the cache under its limit, dropping the least recently used files. */
    private fun trimCache(dir: File) {
        val files = dir.listFiles { f -> f.extension == "flac" }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= CACHE_LIMIT_BYTES) break
            total -= f.length()
            f.delete()
        }
    }
}
