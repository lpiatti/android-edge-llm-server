package com.edge.llm.server.model

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Environment
import com.edge.llm.server.util.LogCategory
import com.edge.llm.server.util.ServerConsole
import com.edge.llm.server.util.ServerStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Date

/**
 * Diagnostic report of system physical RAM.
 */
data class MemoryReport(
    val availMemBytes: Long,
    val totalMemBytes: Long,
    val thresholdBytes: Long,
    val isLowMemory: Boolean
) {
    val availMemMb: Long get() = availMemBytes / (1024 * 1024)
    val totalMemMb: Long get() = totalMemBytes / (1024 * 1024)
    val availMemGb: Double get() = availMemBytes / (1024.0 * 1024.0 * 1024.0)
    val totalMemGb: Double get() = totalMemBytes / (1024.0 * 1024.0 * 1024.0)
    val usedMemMb: Long get() = (totalMemBytes - availMemBytes) / (1024 * 1024)
    val percentUsed: Int get() = if (totalMemMb > 0) ((usedMemMb.toDouble() / totalMemMb.toDouble()) * 100).toInt() else 0

    fun formatPhysicalRam(): String {
        return "%.1f GB free / %.1f GB total (%d%% OS used)".format(availMemGb, totalMemGb, percentUsed)
    }
}

/**
 * Result metrics for cache file purge operations.
 */
data class PurgeResult(
    val filesDeleted: Int,
    val bytesFreed: Long
)

/**
 * Feasibility classification levels for loading heavy LLMs.
 */
enum class FeasibilityLevel {
    SAFE,
    TIGHT,
    CRITICAL_OOM_RISK
}

/**
 * Audit outcome evaluating whether selected model fits in available memory.
 */
data class FeasibilityAudit(
    val modelFileName: String,
    val modelSizeBytes: Long,
    val modelSizeMb: Long,
    val estimatedPeakAllocationMb: Long,
    val currentAvailRamMb: Long,
    val totalRamMb: Long,
    val level: FeasibilityLevel,
    val recommendation: String
)

/**
 * Lightweight hardware profile for device-aware RAM & backend hints (e.g., Galaxy S20 FE 6 GB).
 */
data class HardwareProfile(
    val manufacturer: String,
    val model: String,
    val deviceCodename: String,
    val soc: String,
    val cpuCores: Int,
    val primaryAbi: String,
    val isOpenClAvailable: Boolean,
    val totalRamGb: Double,
    val is6GbClass: Boolean,
    val isExynosOrMaliHint: Boolean,
    val advice: String
)

/**
 * Descriptor for a user-supplied ONNX model folder under /sdcard/Download/llm-server/models/onnx/.
 */
data class OnnxModelDescriptor(
    val name: String,
    val dirPath: String,
    val onnxFilePath: String,
    val sizeBytes: Long,
    val hasTokenizer: Boolean,
    val tokenizerType: String?,
    val hasConfig: Boolean,
    val inferredKind: String // "embedding" | "ner" | "generic"
)

/**
 * ModelManager: A thread-safe global singleton that owns the model lifecycle at application level,
 * resolving local storage directory weights, maintaining a persistent 1-model GPU cache slot,
 * and swapping active providers without copying multi-GB model files.
 */
object ModelManager {

    const val DEFAULT_MAX_NUM_TOKENS = 2048
    private const val CACHE_DIR_NAME = "litertlm_cache"
    private const val CACHE_MARKER_FILE = "active_cache_model.txt"
    private const val LOADING_MARKER = "loading.marker"

    @Volatile
    var activeProvider: InferenceProvider = MockInferenceProvider()
        private set

    @Volatile
    var activeModelName: String = "mock-model"
        private set

    @Volatile
    var isMockMode: Boolean = true
        private set

    @Volatile
    var isModelLoaded: Boolean = false
        private set

    @Volatile
    var isLoading: Boolean = false
        private set

    @Volatile
    var activeBackend: InferenceBackend = InferenceBackend.CPU
        private set

    val isGpuActive: Boolean
        get() = activeBackend == InferenceBackend.GPU

    @Volatile
    var loadingError: String? = null
        private set

    /** Absolute path and size of the loaded model file (null/0 in mock mode). */
    @Volatile
    var activeModelPath: String? = null
        private set

    @Volatile
    var activeModelSizeBytes: Long = 0L
        private set

    @Volatile
    var activeModelLoadedAt: Long = 0L
        private set

    /** Context window requested at load time. */
    @Volatile
    var activeMaxNumTokens: Int? = null
        private set

    /** Model id exposed by the APIs: file name without the `.litertlm` extension. */
    val activeModelId: String
        get() = activeModelName.removeSuffix(".litertlm")

    /**
     * Returns a diagnosis if the previous model load never completed (the process was killed
     * during native initialization, typically out of memory), and clears the marker.
     */
    fun consumeStaleLoadingMarker(filesDir: File): String? {
        val marker = File(filesDir, LOADING_MARKER)
        if (!marker.exists()) return null
        val details = try { marker.readText() } catch (e: Exception) { "" }
        marker.delete()
        return "The previous model load did not complete: the app was killed during native engine " +
            "initialization (most likely out of memory or incompatible GPU driver).\n$details\n" +
            "Suggestions: try CPU backend, reduce context window (1K or 2K), or pick a smaller 2B model."
    }

    /** True if a model load is known to have been interrupted by a process kill. */
    fun hasStaleLoadingMarker(filesDir: File): Boolean = File(filesDir, LOADING_MARKER).exists()

    /**
     * Resolves real device physical RAM metrics using ActivityManager.
     */
    fun getSystemMemoryInfo(context: Context): MemoryReport {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        return MemoryReport(
            availMemBytes = memInfo.availMem,
            totalMemBytes = memInfo.totalMem,
            thresholdBytes = memInfo.threshold,
            isLowMemory = memInfo.lowMemory
        )
    }

    /**
     * Resolves hardware characteristics and tailors practical guidance for 6 GB / Exynos devices
     * such as Galaxy S20 FE.
     */
    fun getHardwareProfile(context: Context): HardwareProfile {
        val mem = getSystemMemoryInfo(context)
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val s = Build.SOC_MODEL
                if (!s.isNullOrBlank() && s != Build.UNKNOWN) s else Build.HARDWARE
            } catch (_: Throwable) {
                Build.HARDWARE
            }
        } else {
            Build.HARDWARE
        }
        val boardAndHw = "${Build.HARDWARE} ${Build.BOARD} $soc".lowercase()
        val isExynosOrMali = boardAndHw.contains("exynos") ||
            boardAndHw.contains("universal9") ||
            boardAndHw.contains("s5e") ||
            boardAndHw.contains("mali")

        val openClPaths = listOf(
            "/vendor/lib64/libOpenCL.so",
            "/system/vendor/lib64/libOpenCL.so",
            "/system/lib64/libOpenCL.so"
        )
        val hasOpenCl = openClPaths.any { File(it).exists() }
        val is6Gb = mem.totalMemGb <= 6.5

        val advice = buildString {
            if (is6Gb) {
                append("6 GB RAM class: prefer 1B–1.5B INT4/Q8 models with CTX 1K–2K, or run ONNX helpers (Embeddings/NER/PII).")
            } else {
                append("8+ GB RAM class: 2B models run comfortably on GPU (CTX 2K–4K).")
            }
            if (isExynosOrMali) {
                append(" Exynos/Mali detected: if GPU init fails, switch to CPU mode.")
            }
            if (Build.MANUFACTURER.equals("samsung", ignoreCase = true)) {
                append(" Samsung tip: set Battery to Unrestricted.")
            }
        }

        return HardwareProfile(
            manufacturer = Build.MANUFACTURER.replaceFirstChar { it.uppercase() },
            model = Build.MODEL,
            deviceCodename = Build.DEVICE,
            soc = soc,
            cpuCores = Runtime.getRuntime().availableProcessors(),
            primaryAbi = Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a",
            isOpenClAvailable = hasOpenCl,
            totalRamGb = mem.totalMemGb,
            is6GbClass = is6Gb,
            isExynosOrMaliHint = isExynosOrMali,
            advice = advice
        )
    }

    /**
     * Evaluates whether the selected model can safely fit into available RAM, accounting for
     * backend scratch buffers and KV-cache context size.
     */
    fun auditModelFeasibility(
        context: Context,
        modelFile: File?,
        maxNumTokens: Int = DEFAULT_MAX_NUM_TOKENS,
        backend: InferenceBackend = InferenceBackend.GPU
    ): FeasibilityAudit {
        val mem = getSystemMemoryInfo(context)
        if (modelFile == null || !modelFile.exists()) {
            return FeasibilityAudit(
                modelFileName = "No Model Selected",
                modelSizeBytes = 0L,
                modelSizeMb = 0L,
                estimatedPeakAllocationMb = 0L,
                currentAvailRamMb = mem.availMemMb,
                totalRamMb = mem.totalMemMb,
                level = FeasibilityLevel.SAFE,
                recommendation = "Select a .litertlm model file to evaluate memory feasibility."
            )
        }

        val sizeMb = modelFile.length() / (1024 * 1024)
        val kvMb = ((maxNumTokens.coerceAtLeast(512) / 1024.0) * 160.0).toLong()
        val backendOverheadMb = when (backend) {
            InferenceBackend.GPU -> 500L
            InferenceBackend.NPU -> 350L
            InferenceBackend.CPU -> 250L
        }
        val estimatedPeakMb = (sizeMb * 1.15).toLong() + kvMb + backendOverheadMb

        val (level, rec) = when {
            mem.availMemMb >= estimatedPeakMb + 350L -> {
                FeasibilityLevel.SAFE to "RAM looks sufficient for ${backend.name} (CTX ${maxNumTokens / 1024}K)."
            }
            mem.availMemMb >= sizeMb + 300L -> {
                FeasibilityLevel.TIGHT to "RAM is tight (~${estimatedPeakMb} MB peak vs ${mem.availMemMb} MB free). Prefer CTX 1K/2K or CPU if unstable."
            }
            else -> {
                FeasibilityLevel.CRITICAL_OOM_RISK to "HIGH OOM RISK: estimated peak (~${estimatedPeakMb} MB) exceeds free RAM (${mem.availMemMb} MB). Try CPU, CTX 1K, or a smaller 2B model."
            }
        }

        return FeasibilityAudit(
            modelFileName = modelFile.name,
            modelSizeBytes = modelFile.length(),
            modelSizeMb = sizeMb,
            estimatedPeakAllocationMb = estimatedPeakMb,
            currentAvailRamMb = mem.availMemMb,
            totalRamMb = mem.totalMemMb,
            level = level,
            recommendation = rec
        )
    }

    /**
     * Resolves the app-private cache directory dedicated to LiteRT-LM compiled GPU/runtime artifacts.
     */
    fun getPrivateCacheDirectory(context: Context): File {
        val cacheDir = File(context.cacheDir, CACHE_DIR_NAME)
        if (!cacheDir.exists()) {
            cacheDir.mkdirs()
        }
        return cacheDir
    }

    /**
     * 1-Model Cache Slot: keeps the compiled cache if the same model file is reloaded,
     * and clears it automatically before switching to a different model so storage never grows unbounded.
     */
    fun prepareCacheForModel(context: Context, modelPath: String): File {
        val cacheDir = getPrivateCacheDirectory(context)
        val modelFile = File(modelPath)
        val fingerprint = "$modelPath|${modelFile.length()}|${modelFile.lastModified()}"
        val markerFile = File(cacheDir, CACHE_MARKER_FILE)
        val existing = if (markerFile.exists()) {
            try { markerFile.readText().trim() } catch (e: Exception) { "" }
        } else {
            ""
        }

        if (existing == fingerprint) {
            ServerConsole.log(LogCategory.ENGINE, "Cache Slot: Reusing persistent GPU/runtime cache for ${modelFile.name}.")
        } else {
            val cleared = clearGpuCache(context)
            if (cleared.filesDeleted > 0) {
                ServerConsole.log(LogCategory.ENGINE, "Cache Slot: Model changed — evicted previous cache (${cleared.filesDeleted} files, ${cleared.bytesFreed / (1024 * 1024)} MB).")
            }
            if (!cacheDir.exists()) cacheDir.mkdirs()
            try {
                markerFile.writeText(fingerprint)
            } catch (e: Exception) {
                ServerConsole.log(LogCategory.ENGINE, "Cache Slot warning: failed to write cache marker: ${e.message}")
            }
        }
        return cacheDir
    }

    /**
     * Total bytes currently used by the 1-model compiled cache slot.
     */
    fun getGpuCacheSizeBytes(context: Context): Long {
        val cacheDir = File(context.cacheDir, CACHE_DIR_NAME)
        if (!cacheDir.exists()) return 0L
        return directorySizeBytes(cacheDir)
    }

    /**
     * Explicitly wipes the 1-model LiteRT-LM compiled cache slot (manual user action or model switch).
     */
    fun clearGpuCache(context: Context): PurgeResult {
        val cacheDir = File(context.cacheDir, CACHE_DIR_NAME)
        if (!cacheDir.exists()) return PurgeResult(0, 0L)
        var count = 0
        var bytesFreed = 0L
        cacheDir.walkBottomUp().forEach { f ->
            if (f != cacheDir) {
                val len = if (f.isFile) f.length() else 0L
                if (f.delete()) {
                    if (len > 0 || f.isFile) count++
                    bytesFreed += len
                }
            }
        }
        return PurgeResult(count, bytesFreed)
    }

    /**
     * Cleans legacy duplicate model copies (from old UriHelper cache fallback) and orphan temp artifacts
     * in Downloads, WITHOUT touching the persistent 1-model `litertlm_cache` slot or `onnx/` models.
     */
    fun cleanupLegacyArtifacts(context: Context? = null): PurgeResult {
        var count = 0
        var bytesFreed = 0L

        // 1. Delete legacy duplicate models copied into app cacheDir/models/ by older versions
        if (context != null) {
            try {
                val legacyModelsCache = File(context.cacheDir, "models")
                if (legacyModelsCache.exists()) {
                    legacyModelsCache.walkBottomUp().forEach { f ->
                        if (f != legacyModelsCache) {
                            val size = if (f.isFile) f.length() else 0L
                            if (f.delete()) {
                                count++
                                bytesFreed += size
                            }
                        }
                    }
                    legacyModelsCache.delete()
                }
            } catch (e: Exception) {
                ServerConsole.log(LogCategory.ENGINE, "Legacy cache cleanup warning: ${e.message}")
            }
        }

        // 2. Clean orphan runtime artifacts in /sdcard/Download/llm-server/models/ (preserve .litertlm and subdirs like onnx/)
        try {
            val modelsDir = getModelsDirectory()
            if (modelsDir.exists() && modelsDir.isDirectory) {
                modelsDir.listFiles()?.forEach { file ->
                    val name = file.name
                    if (file.isFile && !name.endsWith(".litertlm", ignoreCase = true) && isOrphanArtifactName(name)) {
                        val size = file.length()
                        if (file.delete()) {
                            count++
                            bytesFreed += size
                            ServerConsole.log(LogCategory.ENGINE, "Cleaned orphan artifact from models folder: $name (${size / 1024} KB)")
                        }
                    }
                }
            }
        } catch (e: Exception) {
            ServerConsole.log(LogCategory.ENGINE, "Warning scanning models directory: ${e.message}")
        }

        // 3. Clean orphan mldrift/cache files in /sdcard/Download/
        try {
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (downloadsDir.exists() && downloadsDir.isDirectory) {
                downloadsDir.listFiles()?.forEach { file ->
                    val name = file.name
                    if (file.isFile && !name.endsWith(".litertlm", ignoreCase = true) && isOrphanArtifactName(name)) {
                        val size = file.length()
                        if (file.delete()) {
                            count++
                            bytesFreed += size
                        }
                    }
                }
            }
        } catch (e: Exception) {
            ServerConsole.log(LogCategory.ENGINE, "Warning scanning Downloads directory: ${e.message}")
        }

        return PurgeResult(count, bytesFreed)
    }

    private fun isOrphanArtifactName(name: String): Boolean {
        return name.contains("_mldrift_") ||
            name.contains("_weight_cache") ||
            name.contains("_program_cache") ||
            name.endsWith(".cache", ignoreCase = true) ||
            name.endsWith(".tmp", ignoreCase = true) ||
            name.startsWith("temp_") ||
            (name.endsWith(".bin", ignoreCase = true) && (name.contains("cache") || name.contains("weight") || name.contains("mldrift")))
    }

    private fun directorySizeBytes(dir: File): Long {
        var total = 0L
        dir.walkTopDown().forEach { f ->
            if (f.isFile) total += f.length()
        }
        return total
    }

    /**
     * Resolves the target server models public directory: /sdcard/Download/llm-server/models/
     */
    fun getModelsDirectory(): File {
        val downloadDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val serverDir = File(downloadDir, "llm-server/models")
        if (!serverDir.exists()) {
            try {
                serverDir.mkdirs()
            } catch (e: Exception) {
                // Ignore failure (permission might be missing yet)
            }
        }
        return serverDir
    }

    /**
     * Resolves the selectable ONNX helper models directory: /sdcard/Download/llm-server/models/onnx/
     */
    fun getOnnxModelsDirectory(): File {
        val onnxDir = File(getModelsDirectory(), "onnx")
        if (!onnxDir.exists()) {
            try {
                onnxDir.mkdirs()
            } catch (e: Exception) {
                // Ignore
            }
        }
        return onnxDir
    }

    /**
     * Scans the models directory and the raw Downloads directory for files ending in ".litertlm".
     */
    fun listLocalModels(): List<File> {
        val filesList = mutableListOf<File>()

        val serverDir = getModelsDirectory()
        if (serverDir.exists() && serverDir.isDirectory) {
            serverDir.listFiles { _, name -> name.endsWith(".litertlm", ignoreCase = true) }?.let {
                filesList.addAll(it)
            }
        }

        val downloadDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (downloadDir.exists() && downloadDir.isDirectory) {
            downloadDir.listFiles { _, name -> name.endsWith(".litertlm", ignoreCase = true) }?.let {
                filesList.addAll(it)
            }
        }

        return filesList.distinctBy { it.absolutePath }.sortedBy { it.name.lowercase() }
    }

    /**
     * Scans /sdcard/Download/llm-server/models/onnx/ for selectable ONNX models (each model in its own subfolder).
     */
    fun listOnnxModels(): List<OnnxModelDescriptor> {
        val onnxRoot = getOnnxModelsDirectory()
        if (!onnxRoot.exists() || !onnxRoot.isDirectory) return emptyList()

        val result = mutableListOf<OnnxModelDescriptor>()
        onnxRoot.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name.lowercase() }?.forEach { dir ->
            val onnxFiles = dir.listFiles { f -> f.isFile && f.name.endsWith(".onnx", ignoreCase = true) }
                ?.sortedBy { it.name.lowercase() }
                .orEmpty()
            val chosenOnnx = onnxFiles.firstOrNull { !it.name.contains("decoder") } ?: onnxFiles.firstOrNull()
            if (chosenOnnx != null) {
                val vocabTxt = File(dir, "vocab.txt")
                val tokenizerJson = File(dir, "tokenizer.json")
                val tokenizerType = when {
                    vocabTxt.exists() -> "vocab.txt"
                    tokenizerJson.exists() -> "tokenizer.json"
                    else -> null
                }
                val configFile = File(dir, "config.json")
                val hasConfig = configFile.exists()
                val inferredKind = inferOnnxKind(dir.name, chosenOnnx.name, configFile)
                val totalBytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

                result.add(
                    OnnxModelDescriptor(
                        name = dir.name,
                        dirPath = dir.absolutePath,
                        onnxFilePath = chosenOnnx.absolutePath,
                        sizeBytes = totalBytes,
                        hasTokenizer = tokenizerType != null,
                        tokenizerType = tokenizerType,
                        hasConfig = hasConfig,
                        inferredKind = inferredKind
                    )
                )
            }
        }
        return result
    }

    private fun inferOnnxKind(dirName: String, onnxName: String, configFile: File): String {
        val lower = "$dirName $onnxName".lowercase()
        if (lower.contains("rerank") || lower.contains("ms-marco") || lower.contains("cross-encoder")) {
            return "reranker"
        }
        if (lower.contains("ner") || lower.contains("pii") || lower.contains("gliner") || lower.contains("token")) {
            return "ner"
        }
        if (lower.contains("embed") || lower.contains("bge") || lower.contains("e5") ||
            lower.contains("minilm") || lower.contains("gte") || lower.contains("mpnet") || lower.contains("arctic")
        ) {
            return "embedding"
        }
        if (configFile.exists()) {
            try {
                val text = configFile.readText()
                if (text.contains("SequenceClassification", ignoreCase = true)) {
                    return "reranker"
                }
                if (text.contains("TokenClassification", ignoreCase = true) || text.contains("\"B-PER\"", ignoreCase = true)) {
                    return "ner"
                }
                if (text.contains("FeatureExtraction", ignoreCase = true) || text.contains("SentenceTransformer", ignoreCase = true)) {
                    return "embedding"
                }
            } catch (e: Exception) {
                // Ignore
            }
        }
        return "generic"
    }

    /**
     * Loads either the mock provider or initializes the real LiteRT-LM engine.
     * Operates strictly on Dispatchers.IO.
     */
    suspend fun loadModel(
        modelPath: String?,
        useMock: Boolean,
        backend: InferenceBackend = InferenceBackend.CPU,
        cacheDir: String? = null,
        maxNumTokens: Int = DEFAULT_MAX_NUM_TOKENS,
        context: Context? = null
    ): Boolean = withContext(Dispatchers.IO) {
        isLoading = true
        activeBackend = InferenceBackend.CPU
        loadingError = null
        val startTime = System.currentTimeMillis()
        val effectiveMaxTokens = maxNumTokens.coerceAtLeast(512)
        val resolvedCacheDir = if (!useMock && !modelPath.isNullOrEmpty() && context != null) {
            prepareCacheForModel(context, modelPath).absolutePath
        } else {
            cacheDir
        }

        ServerConsole.log(
            LogCategory.ENGINE,
            "ModelManager: Swapping model (useMock=$useMock, path=$modelPath, backend=$backend, maxNumTokens=$effectiveMaxTokens, cacheDir=${resolvedCacheDir ?: "default"})..."
        )

        try {
            activeProvider.unload()

            if (useMock) {
                val mockProvider = MockInferenceProvider()
                mockProvider.initialize()
                activeProvider = mockProvider
                activeModelName = "mock-model"
                isMockMode = true
                isModelLoaded = true
                activeBackend = InferenceBackend.CPU
                activeModelPath = null
                activeModelSizeBytes = 0L
                activeModelLoadedAt = System.currentTimeMillis()
                activeMaxNumTokens = null
                ServerConsole.log(LogCategory.ENGINE, "ModelManager: Switched to Mock Model Mode.")
            } else {
                if (modelPath.isNullOrEmpty()) {
                    throw IllegalArgumentException("LiteRT-LM requires a valid model file path")
                }
                val modelFile = File(modelPath)
                if (!modelFile.exists()) {
                    throw IllegalArgumentException("Model file not found: $modelPath")
                }

                val markerDir = context?.filesDir ?: ServerConsole.logFile?.parentFile
                val marker = markerDir?.let { File(it, LOADING_MARKER) }
                val availMb = context?.let { getSystemMemoryInfo(it).availMemMb }
                try {
                    marker?.writeText(
                        "Model: ${modelFile.name}\n" +
                            "SizeMb: ${modelFile.length() / (1024 * 1024)}\n" +
                            "Backend: ${backend.name}\n" +
                            "MaxNumTokens: $effectiveMaxTokens\n" +
                            "AvailRamMbAtLoad: ${availMb ?: "unknown"}\n" +
                            "Started: ${Date()}"
                    )
                } catch (e: Exception) {
                    // Ignore marker write error
                }

                val nativeDir = context?.applicationInfo?.nativeLibraryDir
                val realProvider = LiteRtLmInferenceProvider(
                    modelPath = modelPath,
                    backend = backend,
                    cacheDir = resolvedCacheDir,
                    maxNumTokens = effectiveMaxTokens,
                    nativeLibraryDir = nativeDir
                )
                try {
                    realProvider.initialize()
                } finally {
                    marker?.delete()
                }

                activeProvider = realProvider
                activeModelName = modelFile.name
                activeModelPath = modelPath
                activeModelSizeBytes = modelFile.length()
                activeModelLoadedAt = System.currentTimeMillis()
                activeMaxNumTokens = effectiveMaxTokens
                isMockMode = false
                isModelLoaded = true
                activeBackend = backend
                ServerConsole.log(LogCategory.ENGINE, "ModelManager: Loaded $activeModelName (${backend.name}, CTX=$effectiveMaxTokens).")
            }
            ServerStats.modelLoadTimeMs = System.currentTimeMillis() - startTime
            true
        } catch (e: Exception) {
            val errorMsg = e.message ?: e.toString()
            val hint = if (backend == InferenceBackend.GPU) {
                " (Tip: Try reducing CTX to 1K/2K or switching to CPU backend if GPU OpenCL fails or runs out of RAM.)"
            } else ""
            ServerConsole.log(LogCategory.ENGINE, "ModelManager ERROR: Load failed: $errorMsg$hint")

            val logDir = context?.filesDir ?: ServerConsole.logFile?.parentFile
            if (logDir != null) {
                try {
                    File(logDir, "crash_log.txt").writeText("ENGINE INITIALIZATION FAILURE - ${Date()}\nError: $errorMsg$hint")
                } catch (_: Exception) {}
            }

            loadingError = errorMsg
            isModelLoaded = false
            activeBackend = InferenceBackend.CPU

            try {
                val mock = MockInferenceProvider()
                mock.initialize()
                activeProvider = mock
                activeModelName = "mock-model"
                isMockMode = true
            } catch (_: Exception) {}
            throw e
        } finally {
            isLoading = false
        }
    }

    /**
     * Unloads the active model cleanly. Keeps the 1-model GPU compiled cache intact for fast reloads.
     */
    fun unloadActiveModel() {
        ServerConsole.log(LogCategory.ENGINE, "ModelManager: Unloading active LLM model (preserving 1-model GPU cache slot)...")
        try {
            activeProvider.unload()
        } catch (e: Exception) {
            ServerConsole.log(LogCategory.ENGINE, "Error unloading provider: ${e.message}")
        } finally {
            activeProvider = MockInferenceProvider()
            activeModelName = "mock-model"
            activeModelPath = null
            activeModelSizeBytes = 0L
            activeMaxNumTokens = null
            isMockMode = true
            isModelLoaded = false
            isLoading = false
            activeBackend = InferenceBackend.CPU
            loadingError = null
        }
    }
}
