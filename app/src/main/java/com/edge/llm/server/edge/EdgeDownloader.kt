package com.edge.llm.server.edge

import com.edge.llm.server.util.LogCategory
import com.edge.llm.server.util.ServerConsole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.UUID

/**
 * Pure-Kotlin download security and integrity helpers (unit-tested on JVM).
 */
object DownloadSecurity {

    val DEFAULT_ALLOWED_BASE_DOMAINS = setOf(
        "huggingface.co",
        "hf.co",
        "github.com",
        "githubusercontent.com"
    )

    fun isAllowedUrl(rawUrl: String, extraDomains: Set<String> = emptySet()): Boolean {
        val uri = try {
            URI(rawUrl.trim())
        } catch (_: Exception) {
            return false
        }
        if (!"https".equals(uri.scheme, ignoreCase = true)) return false
        if (!uri.userInfo.isNullOrEmpty()) return false
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
        if (host.isEmpty()) return false

        val allowed = DEFAULT_ALLOWED_BASE_DOMAINS + extraDomains.map { it.lowercase() }
        return allowed.any { domain -> host == domain || host.endsWith(".$domain") }
    }

    fun shouldAttachHfToken(rawUrl: String): Boolean {
        val host = try {
            URI(rawUrl.trim()).host?.lowercase()?.trimEnd('.')
        } catch (_: Exception) {
            null
        } ?: return false
        return host == "huggingface.co" || host == "hf.co"
    }

    fun sanitizeFileName(rawName: String): String {
        val trimmed = rawName.trim()
        if (trimmed.isEmpty() || trimmed == "." || trimmed == "..") {
            throw IllegalArgumentException("Invalid file or folder name: '$rawName'")
        }
        if (trimmed.contains('/') || trimmed.contains('\\') || trimmed.contains("..") || trimmed.contains('\u0000')) {
            throw IllegalArgumentException("Unsafe path characters in name: '$rawName'")
        }
        return trimmed
    }

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        FileInputStream(file).use { fis ->
            while (true) {
                val read = fis.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

@Serializable
data class DownloadFileSpec(
    val url: String,
    val filename: String,
    val sha256: String? = null
)

@Serializable
data class DownloadSnapshot(
    val active: Boolean = false,
    val task_id: String = "",
    val label: String = "",
    val kind: String = "",
    val file_index: Int = 0,
    val total_files: Int = 0,
    val current_file: String = "",
    val bytes_downloaded: Long = 0L,
    val total_bytes: Long = -1L,
    val percent: Int = 0,
    val status: String = "idle", // idle | running | completed | failed | cancelled
    val error: String? = null,
    val finished_at_ms: Long = 0L
)

/**
 * Shared asynchronous downloader for both `webui.zip` updates and trusted Model Hub files.
 * Runs a single active transfer at a time, writes atomically via `.part`, verifies optional SHA-256,
 * and handles redirects manually so HF tokens are never forwarded to third-party CDNs.
 */
object EdgeDownloader {

    private const val MAX_REDIRECTS = 8
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var currentJob: Job? = null

    @Volatile
    private var state: DownloadSnapshot = DownloadSnapshot()

    fun snapshot(): DownloadSnapshot = state

    @Synchronized
    fun startDownload(
        label: String,
        kind: String,
        targetDir: File,
        files: List<DownloadFileSpec>,
        hfToken: String? = null,
        onComplete: ((File) -> Unit)? = null
    ): DownloadSnapshot {
        if (state.active) {
            throw IllegalStateException("Another download is already running (${state.label}). Cancel it first.")
        }
        if (files.isEmpty()) {
            throw IllegalArgumentException("Download file list cannot be empty.")
        }

        val validated = files.map { spec ->
            if (!DownloadSecurity.isAllowedUrl(spec.url)) {
                throw IllegalArgumentException("URL not allowed (HTTPS HuggingFace/GitHub only): ${spec.url}")
            }
            spec.copy(filename = DownloadSecurity.sanitizeFileName(spec.filename))
        }

        val taskId = UUID.randomUUID().toString().take(8)
        state = DownloadSnapshot(
            active = true,
            task_id = taskId,
            label = label,
            kind = kind,
            file_index = 1,
            total_files = validated.size,
            current_file = validated.first().filename,
            status = "running"
        )

        currentJob = scope.launch {
            try {
                if (!targetDir.exists()) targetDir.mkdirs()

                for ((idx, spec) in validated.withIndex()) {
                    if (!isActive) throw CancellationException("Cancelled")
                    val destFile = File(targetDir, spec.filename)
                    val partFile = File(targetDir, "${spec.filename}.part")

                    state = state.copy(
                        file_index = idx + 1,
                        current_file = spec.filename,
                        bytes_downloaded = 0L,
                        total_bytes = -1L,
                        percent = 0
                    )

                    downloadSingleFile(
                        urlStr = spec.url,
                        partFile = partFile,
                        hfToken = hfToken,
                        shouldContinue = { isActive }
                    ) { downloaded, total ->
                        val pct = if (total > 0) ((downloaded * 100L) / total).toInt().coerceIn(0, 100) else 0
                        state = state.copy(
                            bytes_downloaded = downloaded,
                            total_bytes = total,
                            percent = pct
                        )
                    }

                    val expectedHash = spec.sha256?.trim()?.lowercase()?.ifEmpty { null }
                    if (expectedHash != null) {
                        val actual = DownloadSecurity.sha256Hex(partFile)
                        if (actual != expectedHash) {
                            partFile.delete()
                            throw IllegalStateException("SHA-256 mismatch for ${spec.filename}")
                        }
                    }

                    if (destFile.exists()) destFile.delete()
                    if (!partFile.renameTo(destFile)) {
                        partFile.copyTo(destFile, overwrite = true)
                        partFile.delete()
                    }
                }

                onComplete?.invoke(targetDir)
                ServerConsole.log(LogCategory.ENGINE, "Downloader: Completed '$label' (${validated.size} files -> ${targetDir.name}).")
                state = state.copy(
                    active = false,
                    percent = 100,
                    status = "completed",
                    error = null,
                    finished_at_ms = System.currentTimeMillis()
                )
            } catch (e: CancellationException) {
                cleanupPartFiles(targetDir)
                ServerConsole.log(LogCategory.ENGINE, "Downloader: Cancelled '$label'.")
                state = state.copy(
                    active = false,
                    status = "cancelled",
                    error = "Cancelled by user",
                    finished_at_ms = System.currentTimeMillis()
                )
            } catch (e: Exception) {
                cleanupPartFiles(targetDir)
                val msg = e.message ?: e.toString()
                ServerConsole.log(LogCategory.ENGINE, "Downloader ERROR ($label): $msg")
                state = state.copy(
                    active = false,
                    status = "failed",
                    error = msg,
                    finished_at_ms = System.currentTimeMillis()
                )
            } finally {
                currentJob = null
            }
        }
        return state
    }

    @Synchronized
    fun cancel() {
        currentJob?.cancel()
    }

    private fun cleanupPartFiles(dir: File) {
        try {
            dir.listFiles { _, name -> name.endsWith(".part") }?.forEach { it.delete() }
        } catch (_: Exception) {}
    }

    private fun downloadSingleFile(
        urlStr: String,
        partFile: File,
        hfToken: String?,
        shouldContinue: () -> Boolean,
        onProgress: (Long, Long) -> Unit
    ) {
        var currentUrl = urlStr
        var redirects = 0
        var conn: HttpURLConnection? = null

        while (true) {
            if (!DownloadSecurity.isAllowedUrl(currentUrl)) {
                throw SecurityException("Redirect target host not allowed: $currentUrl")
            }
            val url = URL(currentUrl)
            val c = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "Android-Edge-LLM-Server/2.2")
                if (!hfToken.isNullOrBlank() && DownloadSecurity.shouldAttachHfToken(currentUrl)) {
                    setRequestProperty("Authorization", "Bearer ${hfToken.trim()}")
                }
            }
            val code = c.responseCode
            if (code in 300..399) {
                val location = c.getHeaderField("Location")
                c.disconnect()
                if (location.isNullOrBlank()) throw IllegalStateException("Redirect ($code) missing Location header")
                val resolved = URL(url, location).toString()
                redirects++
                if (redirects > MAX_REDIRECTS) throw IllegalStateException("Too many redirects")
                currentUrl = resolved
                continue
            }
            if (code !in 200..299) {
                val errBody = try { c.errorStream?.bufferedReader()?.readText()?.take(200) } catch (_: Exception) { null }
                c.disconnect()
                val hint = if (code == 401 || code == 403) " (Gated/private repo? Set an HF Read Token in Settings.)" else ""
                throw IllegalStateException("HTTP $code downloading ${partFile.name}$hint${if (!errBody.isNullOrBlank()) ": $errBody" else ""}")
            }
            conn = c
            break
        }

        try {
            val totalBytes = conn!!.contentLengthLong
            var downloaded = 0L
            var lastEmitMs = 0L
            val buf = ByteArray(32 * 1024)

            conn.inputStream.use { input ->
                FileOutputStream(partFile).use { output ->
                    while (true) {
                        if (!shouldContinue()) throw CancellationException("Cancelled")
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmitMs > 250L) {
                            lastEmitMs = now
                            onProgress(downloaded, totalBytes)
                        }
                    }
                }
            }
            onProgress(downloaded, totalBytes)
        } finally {
            conn?.disconnect()
        }
    }
}
