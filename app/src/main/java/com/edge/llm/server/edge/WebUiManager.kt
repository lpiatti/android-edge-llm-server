package com.edge.llm.server.edge

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

@Serializable
data class WebUiManifest(
    val version: String,
    val min_app_version: String = "2.2.0",
    val sha256: String? = null,
    val notes: String = "",
    val zip_url: String? = null
)

/**
 * Pure-Kotlin safe zip extractor with Zip-Slip protection, size cap, SHA-256 check,
 * single-wrapper-dir flattening, and atomic directory swap.
 */
object ZipInstaller {

    const val MAX_UNCOMPRESSED_BYTES = 20L * 1024 * 1024 // 20 MB cap
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun extractSafe(zipFile: File, destDir: File, expectedSha256: String? = null): WebUiManifest? {
        if (!zipFile.exists() || !zipFile.isFile) {
            throw IllegalArgumentException("Zip file not found: ${zipFile.absolutePath}")
        }
        val expected = expectedSha256?.trim()?.lowercase()?.ifEmpty { null }
        if (expected != null) {
            val actual = DownloadSecurity.sha256Hex(zipFile)
            if (actual != expected) {
                throw IllegalStateException("Web UI archive SHA-256 mismatch (expected $expected, got $actual)")
            }
        }

        val parent = destDir.parentFile ?: throw IllegalArgumentException("Destination must have a parent dir")
        if (!parent.exists()) parent.mkdirs()

        val staging = File(parent, "${destDir.name}_tmp_${System.currentTimeMillis()}")
        val backup = File(parent, "${destDir.name}_bak_${System.currentTimeMillis()}")

        try {
            staging.mkdirs()
            val stagingCanonical = staging.canonicalPath
            var totalBytes = 0L
            val buf = ByteArray(16 * 1024)

            ZipInputStream(FileInputStream(zipFile)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val entryName = entry.name.replace('\\', '/')
                    if (entryName.isBlank()) {
                        zis.closeEntry()
                        continue
                    }
                    val target = File(staging, entryName)
                    val targetCanonical = target.canonicalPath
                    if (targetCanonical != stagingCanonical && !targetCanonical.startsWith(stagingCanonical + File.separator)) {
                        throw SecurityException("Zip Slip detected: '$entryName'")
                    }

                    if (entry.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        FileOutputStream(target).use { out ->
                            while (true) {
                                val read = zis.read(buf)
                                if (read <= 0) break
                                totalBytes += read
                                if (totalBytes > MAX_UNCOMPRESSED_BYTES) {
                                    throw IllegalStateException("Zip exceeds maximum allowed size (${MAX_UNCOMPRESSED_BYTES / (1024 * 1024)} MB)")
                                }
                                out.write(buf, 0, read)
                            }
                        }
                    }
                    zis.closeEntry()
                }
            }

            // If zip wrapped everything inside a single top-level directory (e.g., webui/index.html), flatten it
            var contentRoot = staging
            if (!File(staging, "index.html").isFile) {
                val children = staging.listFiles()?.toList().orEmpty()
                if (children.size == 1 && children[0].isDirectory && File(children[0], "index.html").isFile) {
                    contentRoot = children[0]
                }
            }

            if (!File(contentRoot, "index.html").isFile) {
                throw IllegalArgumentException("Invalid Web UI archive: missing index.html")
            }

            // Prepare clean dir for swap
            val finalStaging = if (contentRoot == staging) {
                staging
            } else {
                val moved = File(parent, "${destDir.name}_flat_${System.currentTimeMillis()}")
                if (!contentRoot.renameTo(moved)) {
                    contentRoot.copyRecursively(moved, overwrite = true)
                }
                staging.deleteRecursively()
                moved
            }

            // Atomic swap with rollback safety
            var movedOld = false
            if (destDir.exists()) {
                if (!destDir.renameTo(backup)) {
                    destDir.deleteRecursively()
                } else {
                    movedOld = true
                }
            }
            if (!finalStaging.renameTo(destDir)) {
                if (movedOld && backup.exists()) backup.renameTo(destDir)
                throw IllegalStateException("Failed to activate extracted Web UI directory")
            }
            if (backup.exists()) backup.deleteRecursively()

            val manifestFile = File(destDir, "manifest.json")
            return if (manifestFile.isFile) {
                try {
                    json.decodeFromString(WebUiManifest.serializer(), manifestFile.readText(Charsets.UTF_8))
                } catch (_: Exception) {
                    null
                }
            } else {
                null
            }
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw e
        }
    }
}

/**
 * Manages hot-updatable external Web UI files under `filesDir/webui/`.
 * Falls back to the minimal built-in bootstrap page inside APK assets when not yet installed.
 */
object WebUiManager {

    const val DEFAULT_BASE_URL = "https://github.com/lpiatti/android-edge-llm-server/releases/download/dev-latest"
    private const val PREF_WEBUI_BASE_URL = "webui_base_url"
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun getWebUiDir(context: Context): File = File(context.filesDir, "webui")

    fun isInstalled(context: Context): Boolean = File(getWebUiDir(context), "index.html").isFile

    fun getBaseUrl(context: Context): String {
        val prefs = context.getSharedPreferences("llm_server_prefs", Context.MODE_PRIVATE)
        return prefs.getString(PREF_WEBUI_BASE_URL, DEFAULT_BASE_URL)
            ?.trim()
            ?.trimEnd('/')
            ?.ifEmpty { DEFAULT_BASE_URL }
            ?: DEFAULT_BASE_URL
    }

    fun setBaseUrl(context: Context, rawUrl: String): String {
        val clean = rawUrl.trim().trimEnd('/')
        if (!DownloadSecurity.isAllowedUrl(clean)) {
            throw IllegalArgumentException("Base URL must be HTTPS on github.com or huggingface.co")
        }
        context.getSharedPreferences("llm_server_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString(PREF_WEBUI_BASE_URL, clean)
            .apply()
        return clean
    }

    fun getInstalledManifest(context: Context): WebUiManifest? {
        if (!isInstalled(context)) return null
        val mf = File(getWebUiDir(context), "manifest.json")
        if (!mf.isFile) return WebUiManifest(version = "custom")
        return try {
            json.decodeFromString(WebUiManifest.serializer(), mf.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            WebUiManifest(version = "unknown")
        }
    }

    fun fetchRemoteManifest(baseUrl: String): WebUiManifest {
        val cleanBase = baseUrl.trim().trimEnd('/')
        val manifestUrl = "$cleanBase/manifest.json"
        if (!DownloadSecurity.isAllowedUrl(manifestUrl)) {
            throw IllegalArgumentException("Remote manifest URL not allowed: $manifestUrl")
        }
        val conn = (URL(manifestUrl).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("User-Agent", "Android-Edge-LLM-Server/2.2")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code fetching manifest.json")
            }
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            return json.decodeFromString(WebUiManifest.serializer(), text)
        } finally {
            conn.disconnect()
        }
    }

    fun installFromZip(context: Context, zipFile: File, expectedSha256: String? = null): WebUiManifest? {
        return ZipInstaller.extractSafe(zipFile, getWebUiDir(context), expectedSha256)
    }

    fun resetToBootstrap(context: Context) {
        val dir = getWebUiDir(context)
        if (dir.exists()) dir.deleteRecursively()
    }
}
