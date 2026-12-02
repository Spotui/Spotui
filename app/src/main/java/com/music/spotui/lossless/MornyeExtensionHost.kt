package com.music.spotui.lossless

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import com.mornye.backend.ExtensionManager
import com.mornye.backend.ExtensionRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.KeyStore
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Hosts the official Mornye extension runtime and its configured registries. */
object MornyeExtensionHost {
    const val DEFAULT_REGISTRY =
        "https://raw.githubusercontent.com/mornyeapp/Mornye-Extension/main/registry.json"
    const val CALLBACK_URI = "spotui://extension/session-grant"

    private const val TAG = "MornyeExtensionHost"
    private const val PREFS = "mornye_extensions"
    private const val KEY_PREFS = "mornye_extension_secret"
    private const val CALLBACK_KEY = "master_key_ciphertext"
    private const val KEY_ALIAS = "spotui.mornye.extension.master"
    private const val APP_VERSION = "5.4.0"
    private val authWaiters = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    data class CatalogEntry(
        val id: String,
        val displayName: String,
        val description: String,
        val tags: List<String>,
        val registryUrl: String,
        val registryName: String,
    )

    data class DownloadedFlac(val file: File, val provider: String, val bitDepth: Int)

    private data class Runtime(
        val manager: ExtensionManager,
        val repository: ExtensionRepository,
        val sourceDir: File,
        val packageDir: File,
        val cacheDir: File,
        val registryUrls: MutableList<String>,
    )

    @Volatile private var runtime: Runtime? = null
    private val lock = Any()

    suspend fun catalog(context: Context, registryUrls: List<String>): List<CatalogEntry> =
        withContext(Dispatchers.IO) {
            val host = runtime(context)
            setRegistries(host, registryUrls)
            val json = JSONObject(host.repository.catalog(true))
            val rows = json.optJSONArray("extensions") ?: JSONArray()
            buildList {
                for (i in 0 until rows.length()) {
                    val item = rows.optJSONObject(i) ?: continue
                    if (!item.optString("category").equals("download", true)) continue
                    val tags = item.optJSONArray("tags")?.let { array ->
                        (0 until array.length()).map { array.optString(it) }
                    }.orEmpty()
                    add(
                        CatalogEntry(
                            id = item.optString("id"),
                            displayName = item.optString("display_name").ifBlank { item.optString("name") },
                            description = item.optString("description"),
                            tags = tags,
                            registryUrl = item.optString("registry_url"),
                            registryName = item.optString("registry_name"),
                        ),
                    )
                }
            }.filter { it.id.isNotBlank() }.distinctBy { it.id }
        }

    suspend fun installed(context: Context): Set<String> = withContext(Dispatchers.IO) {
        val rows = JSONArray(runtime(context).manager.installed())
        buildSet {
            for (i in 0 until rows.length()) rows.optJSONObject(i)?.optString("id")
                ?.takeIf(String::isNotBlank)?.let(::add)
        }
    }

    fun selected(context: Context): List<String> = readStringList(context, "selected_download_providers")

    fun registryUrls(context: Context): List<String> = readStringList(context, "registry_urls", listOf(DEFAULT_REGISTRY))
        .let { values -> (listOf(DEFAULT_REGISTRY) + values).distinct() }

    fun saveRegistries(context: Context, urls: List<String>) {
        val normalized = (listOf(DEFAULT_REGISTRY) + urls)
            .map(String::trim).filter { it.startsWith("https://") }.distinct()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("registry_urls", JSONArray(normalized).toString()).apply()
    }

    suspend fun install(context: Context, entry: CatalogEntry) = withContext(Dispatchers.IO) {
        val host = runtime(context)
        val packagePath = host.repository.download(entry.id, host.packageDir.absolutePath, entry.registryUrl)
        val original = File(packagePath)
        val patched = File(host.packageDir, "${entry.id}.spotui.sflx")
        rewriteCallback(original, patched)
        host.manager.install(patched.absolutePath)
        host.manager.setEnabled(entry.id, true)
        host.manager.loadAll()
    }

    suspend fun uninstall(context: Context, id: String) = withContext(Dispatchers.IO) {
        val host = runtime(context)
        host.manager.remove(id)
        val active = selected(context).filterNot { it == id }
        saveSelected(context, active)
        host.manager.setProviderPriority("download", active)
        host.manager.setFallbackProviders(active)
    }

    suspend fun setSelected(context: Context, ids: List<String>) = withContext(Dispatchers.IO) {
        val host = runtime(context)
        val installed = installed(context)
        val available = ids.distinct().filter { it in installed }
        saveSelected(context, available)
        host.manager.setProviderPriority("download", available)
        host.manager.setFallbackProviders(available)
    }

    /** Resolve a Spotify track through the user's installed Mornye download providers. */
    suspend fun downloadFlac(
        context: Context,
        spotifyId: String,
        info: LosslessSource.TrackInfo,
        output: File,
        preferHiRes: Boolean,
    ): DownloadedFlac? = withContext(Dispatchers.IO) {
        val host = runtime(context)
        val providers = selected(context).filter { id -> id in installed(context) }
        if (providers.isEmpty()) return@withContext null
        host.manager.setProviderPriority("download", providers)
        output.parentFile?.mkdirs()
        if (output.exists()) output.delete()
        val request = JSONObject()
            .put("contract_version", 1)
            .put("spotify_id", spotifyId)
            .put("isrc", info.isrc)
            .put("track_name", info.title)
            .put("artist_name", info.artist)
            .put("duration_ms", info.durationSec * 1000L)
            .put("quality", if (preferHiRes) "HI_RES_LOSSLESS" else "LOSSLESS")
            .put("output_ext", ".flac")
            .put("output_path", output.absolutePath)
            .put("output_dir", output.parentFile?.absolutePath.orEmpty())
            .put("use_extensions", true)
            .put("use_fallback", true)
            .put("allow_quality_variant", false)
            .put("embed_metadata", true)
            .put("item_id", "spotui-$spotifyId-${System.currentTimeMillis()}")

        var response = JSONObject(host.manager.downloadByStrategy(request.toString()))
        if (response.optString("error_type") == "verification_required") {
            val provider = response.optString("service").ifBlank { providers.first() }
            if (!openVerification(context, host, provider)) return@withContext null
            response = JSONObject(host.manager.downloadByStrategy(request.toString()))
        }
        if (!response.optBoolean("success")) {
            Log.d(TAG, "Mornye providers missed track: ${response.optString("error")}")
            output.delete()
            return@withContext null
        }
        val downloaded = File(response.optString("file_path").ifBlank { output.absolutePath })
        if (!downloaded.isFile || !isFlac(downloaded)) {
            Log.w(TAG, "Mornye provider returned a non-FLAC file; rejecting result")
            downloaded.delete()
            output.delete()
            return@withContext null
        }
        val bits = response.optInt("actual_bit_depth", 16).coerceIn(8, 32)
        DownloadedFlac(downloaded, response.optString("service").ifBlank { "Mornye" }, bits)
    }

    /** Called by MainActivity for `spotui://extension/session-grant` callbacks. */
    suspend fun handleCallback(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        if (uri.scheme != "spotui" || uri.host != "extension" || uri.path != "/session-grant") return@withContext false
        val state = uri.getQueryParameter("state").orEmpty()
        val grant = uri.getQueryParameter("grant").orEmpty()
        if (state.isBlank() || grant.isBlank()) return@withContext false
        val host = runtime(context)
        val extensionId = host.manager.environment().use { it.resolveCallbackState(state) }
        host.manager.environment().use { it.setSessionGrant(extensionId, grant) }
        val result = host.manager.invokeAction(extensionId, "completeGrant")
        val ok = runCatching { JSONObject(result).optBoolean("success", false) }.getOrDefault(false)
        authWaiters.remove(extensionId)?.complete(ok)
        ok
    }

    private suspend fun openVerification(context: Context, host: Runtime, extensionId: String): Boolean {
        val pendingJson = host.manager.getExtensionPendingAuthJson(extensionId)
        val pending = runCatching { JSONObject(pendingJson) }.getOrNull() ?: return false
        val authUrl = pending.optString("auth_url")
        if (authUrl.isBlank()) return false
        val waiter = CompletableDeferred<Boolean>()
        authWaiters[extensionId] = waiter
        return try {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(authUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            kotlinx.coroutines.withTimeoutOrNull(180_000) { waiter.await() } == true
        } catch (error: Exception) {
            Log.w(TAG, "Could not start Mornye verification", error)
            false
        } finally {
            authWaiters.remove(extensionId, waiter)
        }
    }

    private fun runtime(context: Context): Runtime = runtime ?: synchronized(lock) {
        runtime ?: run {
            val app = context.applicationContext
            val root = File(app.filesDir, "mornye").apply { mkdirs() }
            val sourceDir = File(root, "extensions").apply { mkdirs() }
            val packageDir = File(root, "packages").apply { mkdirs() }
            val dataDir = File(app.noBackupFilesDir, "mornye-extension-data").apply { mkdirs() }
            val cacheDir = File(app.cacheDir, "mornye-extension-registry").apply { mkdirs() }
            val manager = ExtensionManager.withLyricsSettings(
                sourceDir.canonicalPath,
                dataDir.canonicalPath,
                masterKey(app),
                APP_VERSION,
                30_000uL,
                "[]",
                "{}",
            )
            manager.environment().use { environment ->
                environment.setAllowedDownloadDirectories(listOf(app.filesDir.canonicalPath, app.cacheDir.canonicalPath))
                environment.setNetworkCompatibilityOptions(false, false)
            }
            manager.loadAll()
            val installedRows = JSONArray(manager.installed())
            val installedIds = (0 until installedRows.length())
                .mapNotNull { installedRows.optJSONObject(it)?.optString("id")?.takeIf(String::isNotBlank) }
                .toSet()
            val activeProviders = selected(app).filter { it in installedIds }
            manager.setProviderPriority("download", activeProviders)
            manager.setFallbackProviders(activeProviders)
            val repository = ExtensionRepository(manager, cacheDir.canonicalPath)
            val urls = registryUrls(app).toMutableList()
            repository.setRegistryUrls(urls)
            Runtime(manager, repository, sourceDir, packageDir, cacheDir, urls).also { runtime = it }
        }
    }

    private fun setRegistries(host: Runtime, urls: List<String>) {
        val normalized = (listOf(DEFAULT_REGISTRY) + urls)
            .map(String::trim).filter { it.startsWith("https://") }.distinct()
        if (normalized != host.registryUrls) {
            host.repository.setRegistryUrls(normalized)
            host.registryUrls.clear()
            host.registryUrls.addAll(normalized)
        }
    }

    private fun saveSelected(context: Context, ids: List<String>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("selected_download_providers", JSONArray(ids.distinct()).toString()).apply()
    }

    private fun readStringList(context: Context, key: String, fallback: List<String> = emptyList()): List<String> {
        val encoded = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key, null)
            ?: return fallback
        return runCatching {
            val array = JSONArray(encoded)
            (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
        }.getOrDefault(fallback)
    }

    private fun rewriteCallback(source: File, destination: File) {
        val temp = File(destination.parentFile, "${destination.name}.tmp")
        ZipInputStream(FileInputStream(source)).use { input ->
            ZipOutputStream(FileOutputStream(temp)).use { output ->
                var entry = input.nextEntry
                while (entry != null) {
                    val data = if (entry.name == "manifest.json") {
                        val manifest = JSONObject(String(input.readBytes(), Charsets.UTF_8))
                        val signed = manifest.optJSONObject("signedSession")
                        signed?.put("callbackUrl", CALLBACK_URI)
                        manifest.toString().toByteArray()
                    } else input.readBytes()
                    output.putNextEntry(ZipEntry(entry.name))
                    output.write(data)
                    output.closeEntry()
                    input.closeEntry()
                    entry = input.nextEntry
                }
            }
        }
        if (!temp.renameTo(destination)) {
            temp.copyTo(destination, overwrite = true)
            temp.delete()
        }
    }

    private fun isFlac(file: File): Boolean = runCatching {
        FileInputStream(file).use { input ->
            input.readNBytes(4).contentEquals(byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte()))
        }
    }.getOrDefault(false)

    private fun masterKey(context: Context): String {
        val prefs = context.getSharedPreferences(KEY_PREFS, Context.MODE_PRIVATE)
        prefs.getString(CALLBACK_KEY, null)?.let { encrypted ->
            return decryptMasterKey(encrypted)
        }
        val raw = ByteArray(32).also(SecureRandom()::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keystoreKey())
        val encrypted = cipher.doFinal(raw)
        prefs.edit().putString(
            CALLBACK_KEY,
            Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP),
        ).apply()
        return Base64.encodeToString(raw, Base64.NO_WRAP)
    }

    private fun decryptMasterKey(encoded: String): String {
        val bytes = Base64.decode(encoded, Base64.DEFAULT)
        val iv = bytes.copyOfRange(0, 12)
        val payload = bytes.copyOfRange(12, bytes.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, keystoreKey(), GCMParameterSpec(128, iv))
        return Base64.encodeToString(cipher.doFinal(payload), Base64.NO_WRAP)
    }

    private fun keystoreKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build(),
            )
            generateKey()
        }
    }
}
