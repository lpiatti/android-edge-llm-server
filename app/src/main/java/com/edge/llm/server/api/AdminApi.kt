package com.edge.llm.server.api

import android.content.Context
import com.edge.llm.server.edge.DownloadFileSpec
import com.edge.llm.server.edge.DownloadSecurity
import com.edge.llm.server.edge.DownloadSnapshot
import com.edge.llm.server.edge.EdgeDownloader
import com.edge.llm.server.edge.OnnxEmbeddingEngine
import com.edge.llm.server.edge.OnnxNerEngine
import com.edge.llm.server.edge.OnnxRerankerEngine
import com.edge.llm.server.edge.WebUiManager
import com.edge.llm.server.edge.WebUiManifest
import com.edge.llm.server.model.InferenceBackend
import com.edge.llm.server.model.ModelManager
import com.edge.llm.server.model.RequestQueue
import com.edge.llm.server.service.LlmServerService
import com.edge.llm.server.util.LogCategory
import com.edge.llm.server.util.ServerConsole
import com.edge.llm.server.util.ServerStats
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File

@Serializable
private data class AdminOkResponse(val ok: Boolean = true, val message: String? = null)

@Serializable
private data class AdminLlmStatus(
    val loaded: Boolean,
    val loading: Boolean,
    val is_mock: Boolean,
    val model_name: String,
    val model_id: String,
    val model_path: String?,
    val backend: String,
    val max_num_tokens: Int?,
    val load_time_ms: Long,
    val error: String?,
    val auto_load_on_start: Boolean = false
)

@Serializable
private data class AdminRamStatus(
    val avail_mb: Long,
    val total_mb: Long,
    val percent_used: Int,
    val low_memory: Boolean,
    val jvm_used_mb: Long,
    val jvm_max_mb: Long,
    val gpu_cache_bytes: Long
)

@Serializable
private data class AdminHardwareStatus(
    val manufacturer: String,
    val model: String,
    val soc: String,
    val cpu_cores: Int,
    val opencl_available: Boolean,
    val is_6gb_class: Boolean,
    val is_exynos_or_mali_hint: Boolean,
    val advice: String
)

@Serializable
private data class AdminStatsStatus(
    val total_requests: Int,
    val queued_requests: Int,
    val active_connections: Int,
    val last_ttft_ms: Long,
    val last_tps: Double,
    val total_tokens: Int
)

@Serializable
private data class AdminEdgeStatus(
    val embedding_loaded: Boolean,
    val embedding_model: String?,
    val embedding_dim: Int,
    val embedding_error: String?,
    val ner_loaded: Boolean,
    val ner_model: String?,
    val ner_error: String?,
    val anonymizer_mode: String,
    val reranker_loaded: Boolean,
    val reranker_model: String?,
    val reranker_error: String?,
    val tts_ready: Boolean,
    val ocr_ready: Boolean
)

@Serializable
private data class AdminCrashLogResponse(
    val exists: Boolean,
    val content: String? = null,
    val modified_ms: Long? = null
)

@Serializable
private data class AdminWebUiSummary(
    val is_bootstrap: Boolean,
    val installed_version: String?,
    val base_url: String
)

@Serializable
private data class AdminStatusResponse(
    val app_version: String,
    val uptime_seconds: Long,
    val bind_host: String,
    val api_key_enabled: Boolean,
    val hf_token_set: Boolean,
    val llm: AdminLlmStatus,
    val ram: AdminRamStatus,
    val hardware: AdminHardwareStatus,
    val stats: AdminStatsStatus,
    val edge: AdminEdgeStatus,
    val webui: AdminWebUiSummary,
    val download: DownloadSnapshot
)

@Serializable
private data class AdminLlmModelItem(
    val name: String,
    val path: String,
    val size_bytes: Long,
    val size_mb: Long
)

@Serializable
private data class AdminOnnxModelItem(
    val name: String,
    val dir_path: String,
    val onnx_file_path: String,
    val size_bytes: Long,
    val has_tokenizer: Boolean,
    val tokenizer_type: String?,
    val has_config: Boolean,
    val inferred_kind: String
)

@Serializable
private data class AdminModelsResponse(
    val models_dir: String,
    val onnx_dir: String,
    val llm_models: List<AdminLlmModelItem>,
    val onnx_models: List<AdminOnnxModelItem>
)

@Serializable
private data class AdminLoadModelRequest(
    val path: String? = null,
    val use_mock: Boolean = false,
    val backend: String = "GPU",
    val max_num_tokens: Int = ModelManager.DEFAULT_MAX_NUM_TOKENS
)

@Serializable
private data class AdminLoadModelResponse(
    val ok: Boolean,
    val model_name: String,
    val backend: String,
    val max_num_tokens: Int?,
    val load_time_ms: Long
)

@Serializable
private data class AdminCacheClearResponse(
    val ok: Boolean,
    val files_deleted: Int,
    val bytes_freed: Long
)

@Serializable
private data class AdminLogItem(
    val timestamp: String,
    val category: String,
    val message: String
)

@Serializable
private data class AdminLogsResponse(val entries: List<AdminLogItem>)

@Serializable
private data class AdminOnnxLoadRequest(val dir_path: String)

@Serializable
private data class AdminOnnxEmbeddingLoadResponse(
    val ok: Boolean,
    val model: String?,
    val dimension: Int
)

@Serializable
private data class AdminPinChangeRequest(val new_pin: String)

@Serializable
private data class AdminHfTokenRequest(val token: String? = null)

@Serializable
private data class AdminAutoLoadRequest(val enabled: Boolean)

@Serializable
private data class AdminUiInfoResponse(
    val app_version: String,
    val is_bootstrap: Boolean,
    val installed: WebUiManifest?,
    val base_url: String,
    val remote: WebUiManifest? = null,
    val remote_error: String? = null
)

@Serializable
private data class AdminUiUpdateRequest(val base_url: String? = null)

@Serializable
private data class AdminDownloadStartRequest(
    val kind: String, // "llm" | "onnx"
    val label: String,
    val folder_name: String? = null,
    val files: List<DownloadFileSpec>
)

fun Route.installAdminRoutes(
    context: Context,
    appVersion: String,
    startTimeMs: Long,
    queueProvider: () -> RequestQueue?
) {
    post("/admin/auth/verify") {
        if (!requireAdminPin(call)) return@post
        call.respond(AdminOkResponse(ok = true, message = "PIN verified"))
    }

    get("/admin/status") {
        if (!requireAdminPin(call)) return@get
        val mem = ModelManager.getSystemMemoryInfo(context)
        val hw = ModelManager.getHardwareProfile(context)
        val rt = Runtime.getRuntime()
        val jvmUsedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
        val jvmMaxMb = rt.maxMemory() / (1024 * 1024)
        val queue = queueProvider()
        val prefs = context.getSharedPreferences("llm_server_prefs", Context.MODE_PRIVATE)
        val hfSet = !prefs.getString("hf_token", null).isNullOrBlank()
        val installedManifest = WebUiManager.getInstalledManifest(context)

        call.respond(
            AdminStatusResponse(
                app_version = appVersion,
                uptime_seconds = (System.currentTimeMillis() - startTimeMs) / 1000L,
                bind_host = LlmServerService.activeBindHost,
                api_key_enabled = ApiKeyStore.isEnabled,
                hf_token_set = hfSet,
                llm = AdminLlmStatus(
                    loaded = ModelManager.isModelLoaded,
                    loading = ModelManager.isLoading,
                    is_mock = ModelManager.isMockMode,
                    model_name = ModelManager.activeModelName,
                    model_id = ModelManager.activeModelId,
                    model_path = ModelManager.activeModelPath,
                    backend = ModelManager.activeBackend.name,
                    max_num_tokens = ModelManager.activeMaxNumTokens,
                    load_time_ms = ServerStats.modelLoadTimeMs,
                    error = ModelManager.loadingError,
                    auto_load_on_start = prefs.getBoolean(LlmServerService.PREF_AUTO_LOAD_MODEL_ON_START, false)
                ),
                ram = AdminRamStatus(
                    avail_mb = mem.availMemMb,
                    total_mb = mem.totalMemMb,
                    percent_used = mem.percentUsed,
                    low_memory = mem.isLowMemory,
                    jvm_used_mb = jvmUsedMb,
                    jvm_max_mb = jvmMaxMb,
                    gpu_cache_bytes = ModelManager.getGpuCacheSizeBytes(context)
                ),
                hardware = AdminHardwareStatus(
                    manufacturer = hw.manufacturer,
                    model = hw.model,
                    soc = hw.soc,
                    cpu_cores = hw.cpuCores,
                    opencl_available = hw.isOpenClAvailable,
                    is_6gb_class = hw.is6GbClass,
                    is_exynos_or_mali_hint = hw.isExynosOrMaliHint,
                    advice = hw.advice
                ),
                stats = AdminStatsStatus(
                    total_requests = ServerStats.totalRequests,
                    queued_requests = queue?.queuedRequestsCount ?: ServerStats.queuedRequests,
                    active_connections = ServerStats.activeConnections,
                    last_ttft_ms = ServerStats.lastTtftMs,
                    last_tps = ServerStats.lastGenerationSpeedTps,
                    total_tokens = ServerStats.totalTokensGenerated
                ),
                edge = AdminEdgeStatus(
                    embedding_loaded = OnnxEmbeddingEngine.isLoaded,
                    embedding_model = OnnxEmbeddingEngine.activeModelName,
                    embedding_dim = OnnxEmbeddingEngine.embeddingDimension,
                    embedding_error = OnnxEmbeddingEngine.lastError,
                    ner_loaded = OnnxNerEngine.isLoaded,
                    ner_model = OnnxNerEngine.activeModelName,
                    ner_error = OnnxNerEngine.lastError,
                    anonymizer_mode = if (OnnxNerEngine.isLoaded) "hybrid (rules + onnx-ner)" else "rules (deterministic)",
                    reranker_loaded = OnnxRerankerEngine.isLoaded,
                    reranker_model = OnnxRerankerEngine.activeModelName,
                    reranker_error = OnnxRerankerEngine.lastError,
                    tts_ready = true,
                    ocr_ready = true
                ),
                webui = AdminWebUiSummary(
                    is_bootstrap = installedManifest == null,
                    installed_version = installedManifest?.version,
                    base_url = WebUiManager.getBaseUrl(context)
                ),
                download = EdgeDownloader.snapshot()
            )
        )
    }

    get("/admin/models") {
        if (!requireAdminPin(call)) return@get
        val llms = ModelManager.listLocalModels().map { f ->
            AdminLlmModelItem(f.name, f.absolutePath, f.length(), f.length() / (1024 * 1024))
        }
        val onnx = ModelManager.listOnnxModels().map { d ->
            AdminOnnxModelItem(d.name, d.dirPath, d.onnxFilePath, d.sizeBytes, d.hasTokenizer, d.tokenizerType, d.hasConfig, d.inferredKind)
        }
        call.respond(
            AdminModelsResponse(
                models_dir = ModelManager.getModelsDirectory().absolutePath,
                onnx_dir = ModelManager.getOnnxModelsDirectory().absolutePath,
                llm_models = llms,
                onnx_models = onnx
            )
        )
    }

    post("/admin/model/load") {
        if (!requireAdminPin(call)) return@post
        try {
            val req = call.receive<AdminLoadModelRequest>()
            if (ModelManager.isLoading) {
                call.respond(
                    HttpStatusCode.Conflict,
                    OaiErrorBody(OaiError("A model is already loading. Wait for completion.", "server_error"))
                )
                return@post
            }

            val backend = when (req.backend.uppercase()) {
                "GPU" -> InferenceBackend.GPU
                "NPU" -> InferenceBackend.NPU
                else -> InferenceBackend.CPU
            }
            val maxTokens = req.max_num_tokens.coerceIn(512, 32768)

            context.getSharedPreferences("llm_server_prefs", Context.MODE_PRIVATE).edit().apply {
                putBoolean("is_mock_engine", req.use_mock)
                putString("selected_backend", backend.name)
                putBoolean("is_gpu_backend", backend == InferenceBackend.GPU)
                putInt("max_num_tokens", maxTokens)
                if (!req.path.isNullOrBlank()) {
                    putString("selected_model_path", req.path)
                    putString("selected_model_name", File(req.path).name)
                }
                apply()
            }

            ModelManager.loadModel(
                modelPath = req.path,
                useMock = req.use_mock,
                backend = backend,
                maxNumTokens = maxTokens,
                context = context
            )

            call.respond(
                AdminLoadModelResponse(
                    ok = true,
                    model_name = ModelManager.activeModelName,
                    backend = ModelManager.activeBackend.name,
                    max_num_tokens = ModelManager.activeMaxNumTokens,
                    load_time_ms = ServerStats.modelLoadTimeMs
                )
            )
        } catch (e: Exception) {
            ServerConsole.log(LogCategory.SERVER, "ADMIN /model/load error: ${e.message}")
            call.respond(
                HttpStatusCode.BadRequest,
                OaiErrorBody(OaiError(e.message ?: "Failed to load model", "server_error"))
            )
        }
    }

    post("/admin/model/unload") {
        if (!requireAdminPin(call)) return@post
        ModelManager.unloadActiveModel()
        call.respond(AdminOkResponse(ok = true, message = "Model unloaded (GPU cache preserved)."))
    }

    post("/admin/cache/clear") {
        if (!requireAdminPin(call)) return@post
        val res = ModelManager.clearGpuCache(context)
        ServerConsole.log(LogCategory.ENGINE, "Admin cleared GPU cache: ${res.filesDeleted} files, ${res.bytesFreed / (1024 * 1024)} MB.")
        call.respond(AdminCacheClearResponse(ok = true, files_deleted = res.filesDeleted, bytes_freed = res.bytesFreed))
    }

    get("/admin/logs") {
        if (!requireAdminPin(call)) return@get
        val catParam = call.request.queryParameters["category"]?.uppercase()
        val limit = call.request.queryParameters["limit"]?.toIntOrNull()?.coerceIn(1, 200) ?: 150
        val category = when (catParam) {
            "SERVER" -> LogCategory.SERVER
            "ENGINE" -> LogCategory.ENGINE
            "UI" -> LogCategory.UI
            else -> null
        }
        val entries = ServerConsole.getLogs(category).takeLast(limit).map {
            AdminLogItem(it.timestamp, it.category.name, it.message)
        }
        call.respond(AdminLogsResponse(entries))
    }

    post("/admin/logs/clear") {
        if (!requireAdminPin(call)) return@post
        ServerConsole.clear()
        call.respond(AdminOkResponse(ok = true, message = "Logs cleared."))
    }

    post("/admin/onnx/embedding/load") {
        if (!requireAdminPin(call)) return@post
        try {
            val req = call.receive<AdminOnnxLoadRequest>()
            OnnxEmbeddingEngine.load(File(req.dir_path))
            context.getSharedPreferences("llm_server_prefs", Context.MODE_PRIVATE)
                .edit().putString("onnx_embedding_dir", req.dir_path).apply()
            call.respond(AdminOnnxEmbeddingLoadResponse(true, OnnxEmbeddingEngine.activeModelName, OnnxEmbeddingEngine.embeddingDimension))
        } catch (e: Exception) {
            call.respond(HttpStatusCode.BadRequest, OaiErrorBody(OaiError(e.message ?: "Failed to load ONNX embedding model", "invalid_request_error")))
        }
    }

    post("/admin/onnx/embedding/unload") {
        if (!requireAdminPin(call)) return@post
        OnnxEmbeddingEngine.unload()
        context.getSharedPreferences("llm_server_prefs", Context.MODE_PRIVATE).edit().remove("onnx_embedding_dir").apply()
        call.respond(AdminOkResponse(ok = true, message = "ONNX embedding model unloaded."))
    }

    post("/admin/onnx/ner/load") {
        if (!requireAdminPin(call)) return@post
        try {
            val req = call.receive<AdminOnnxLoadRequest>()
            OnnxNerEngine.load(File(req.dir_path))
            context.getSharedPreferences("llm_server_prefs", Context.MODE_PRIVATE)
                .edit().putString("onnx_ner_dir", req.dir_path).apply()
            call.respond(AdminOkResponse(ok = true, message = "Loaded NER model: ${OnnxNerEngine.activeModelName}"))
        } catch (e: Exception) {
            call.respond(HttpStatusCode.BadRequest, OaiErrorBody(OaiError(e.message ?: "Failed to load ONNX NER model", "invalid_request_error")))
        }
    }

    post("/admin/onnx/ner/unload") {
        if (!requireAdminPin(call)) return@post
        OnnxNerEngine.unload()
        context.getSharedPreferences("llm_server_prefs", Context.MODE_PRIVATE).edit().remove("onnx_ner_dir").apply()
        call.respond(AdminOkResponse(ok = true, message = "ONNX NER model unloaded."))
    }

    post("/admin/onnx/reranker/load") {
        if (!requireAdminPin(call)) return@post
        try {
            val req = call.receive<AdminOnnxLoadRequest>()
            OnnxRerankerEngine.load(File(req.dir_path))
            context.getSharedPreferences("llm_server_prefs", Context.MODE_PRIVATE)
                .edit().putString("onnx_reranker_dir", req.dir_path).apply()
            call.respond(AdminOkResponse(ok = true, message = "Loaded Reranker model: ${OnnxRerankerEngine.activeModelName}"))
        } catch (e: Exception) {
            call.respond(HttpStatusCode.BadRequest, OaiErrorBody(OaiError(e.message ?: "Failed to load ONNX reranker model", "invalid_request_error")))
        }
    }

    post("/admin/onnx/reranker/unload") {
        if (!requireAdminPin(call)) return@post
        OnnxRerankerEngine.unload()
        context.getSharedPreferences("llm_server_prefs", Context.MODE_PRIVATE).edit().remove("onnx_reranker_dir").apply()
        call.respond(AdminOkResponse(ok = true, message = "ONNX Reranker model unloaded."))
    }

    get("/admin/crash-log") {
        if (!requireAdminPin(call)) return@get
        val crashFile = File(context.filesDir, "crash_log.txt")
        if (crashFile.exists() && crashFile.isFile) {
            call.respond(
                AdminCrashLogResponse(
                    exists = true,
                    content = crashFile.readText(Charsets.UTF_8).take(16_000),
                    modified_ms = crashFile.lastModified()
                )
            )
        } else {
            call.respond(AdminCrashLogResponse(exists = false))
        }
    }

    // --- Web UI Hot-Updater Endpoints ---

    get("/admin/ui/info") {
        if (!requireAdminPin(call)) return@get
        val checkRemote = call.request.queryParameters["check_remote"]?.equals("true", ignoreCase = true) == true
        val installed = WebUiManager.getInstalledManifest(context)
        val baseUrl = WebUiManager.getBaseUrl(context)
        var remote: WebUiManifest? = null
        var remoteErr: String? = null
        if (checkRemote) {
            try {
                remote = withContext(Dispatchers.IO) { WebUiManager.fetchRemoteManifest(baseUrl) }
            } catch (e: Exception) {
                remoteErr = e.message ?: "Failed to check remote manifest"
            }
        }
        call.respond(
            AdminUiInfoResponse(
                app_version = appVersion,
                is_bootstrap = installed == null,
                installed = installed,
                base_url = baseUrl,
                remote = remote,
                remote_error = remoteErr
            )
        )
    }

    post("/admin/ui/update") {
        if (!requireAdminPin(call)) return@post
        try {
            val req = try { call.receive<AdminUiUpdateRequest>() } catch (_: Exception) { AdminUiUpdateRequest() }
            val baseUrl = if (!req.base_url.isNullOrBlank()) {
                WebUiManager.setBaseUrl(context, req.base_url)
            } else {
                WebUiManager.getBaseUrl(context)
            }

            val remote = try {
                withContext(Dispatchers.IO) { WebUiManager.fetchRemoteManifest(baseUrl) }
            } catch (_: Exception) {
                null
            }
            val zipUrl = remote?.zip_url?.takeIf { it.isNotBlank() } ?: "$baseUrl/webui.zip"
            val stagingDir = File(context.cacheDir, "webui_download")
            val snap = EdgeDownloader.startDownload(
                label = "Web UI ${remote?.version ?: "update"}",
                kind = "webui",
                targetDir = stagingDir,
                files = listOf(DownloadFileSpec(url = zipUrl, filename = "webui.zip", sha256 = remote?.sha256)),
                onComplete = { dir ->
                    val zip = File(dir, "webui.zip")
                    WebUiManager.installFromZip(context, zip, remote?.sha256)
                    zip.delete()
                }
            )
            call.respond(snap)
        } catch (e: Exception) {
            call.respond(HttpStatusCode.BadRequest, OaiErrorBody(OaiError(e.message ?: "Failed to start Web UI update", "invalid_request_error")))
        }
    }

    post("/admin/ui/upload") {
        if (!requireAdminPin(call)) return@post
        try {
            val bytes = call.receive<ByteArray>()
            if (bytes.isEmpty() || bytes.size > 20 * 1024 * 1024) {
                call.respond(HttpStatusCode.BadRequest, OaiErrorBody(OaiError("Invalid zip payload size", "invalid_request_error")))
                return@post
            }
            val tmpZip = File(context.cacheDir, "webui_manual_upload.zip")
            try {
                tmpZip.writeBytes(bytes)
                val installed = WebUiManager.installFromZip(context, tmpZip)
                call.respond(AdminOkResponse(ok = true, message = "Installed Web UI ${installed?.version ?: "custom"}"))
            } finally {
                tmpZip.delete()
            }
        } catch (e: Exception) {
            call.respond(HttpStatusCode.BadRequest, OaiErrorBody(OaiError(e.message ?: "Failed to install uploaded Web UI zip", "invalid_request_error")))
        }
    }

    post("/admin/ui/reset") {
        if (!requireAdminPin(call)) return@post
        WebUiManager.resetToBootstrap(context)
        call.respond(AdminOkResponse(ok = true, message = "Reset Web UI to embedded bootstrap."))
    }

    // --- Model Hub Downloader Endpoints ---

    get("/admin/downloads/status") {
        if (!requireAdminPin(call)) return@get
        call.respond(EdgeDownloader.snapshot())
    }

    post("/admin/downloads/start") {
        if (!requireAdminPin(call)) return@post
        try {
            val req = call.receive<AdminDownloadStartRequest>()
            val targetDir = when (req.kind.lowercase()) {
                "llm" -> ModelManager.getModelsDirectory()
                "onnx" -> {
                    val folder = DownloadSecurity.sanitizeFileName(req.folder_name ?: req.label.replace(Regex("[^A-Za-z0-9._-]"), "-"))
                    File(ModelManager.getOnnxModelsDirectory(), folder)
                }
                else -> throw IllegalArgumentException("Unsupported download kind '${req.kind}' (expected 'llm' or 'onnx')")
            }
            val hfToken = context.getSharedPreferences("llm_server_prefs", Context.MODE_PRIVATE)
                .getString("hf_token", null)
            val snap = EdgeDownloader.startDownload(
                label = req.label,
                kind = req.kind.lowercase(),
                targetDir = targetDir,
                files = req.files,
                hfToken = hfToken
            )
            call.respond(snap)
        } catch (e: Exception) {
            call.respond(HttpStatusCode.BadRequest, OaiErrorBody(OaiError(e.message ?: "Failed to start download", "invalid_request_error")))
        }
    }

    post("/admin/downloads/cancel") {
        if (!requireAdminPin(call)) return@post
        EdgeDownloader.cancel()
        call.respond(EdgeDownloader.snapshot())
    }

    // --- Security Settings ---

    post("/admin/settings/pin") {
        if (!requireAdminPin(call)) return@post
        try {
            val req = call.receive<AdminPinChangeRequest>()
            val validated = AdminPinStore.validatePinFormat(req.new_pin)
            AdminPinStore.pin = validated
            context.getSharedPreferences("llm_server_prefs", Context.MODE_PRIVATE)
                .edit().putString("admin_pin", validated).apply()
            ServerConsole.log(LogCategory.SERVER, "Admin PIN updated via Web UI.")
            call.respond(AdminOkResponse(ok = true, message = "Admin PIN updated."))
        } catch (e: Exception) {
            call.respond(HttpStatusCode.BadRequest, OaiErrorBody(OaiError(e.message ?: "Invalid PIN", "invalid_request_error")))
        }
    }

    post("/admin/settings/hf-token") {
        if (!requireAdminPin(call)) return@post
        val req = call.receive<AdminHfTokenRequest>()
        val clean = req.token?.trim()?.ifEmpty { null }
        val prefs = context.getSharedPreferences("llm_server_prefs", Context.MODE_PRIVATE).edit()
        if (clean == null) prefs.remove("hf_token") else prefs.putString("hf_token", clean)
        prefs.apply()
        ServerConsole.log(LogCategory.SERVER, if (clean == null) "HF Token cleared." else "HF Token saved.")
        call.respond(AdminOkResponse(ok = true, message = if (clean == null) "HF Token cleared." else "HF Token saved."))
    }

    post("/admin/settings/auto-load") {
        if (!requireAdminPin(call)) return@post
        val req = call.receive<AdminAutoLoadRequest>()
        context.getSharedPreferences("llm_server_prefs", Context.MODE_PRIVATE)
            .edit()
            .putBoolean(LlmServerService.PREF_AUTO_LOAD_MODEL_ON_START, req.enabled)
            .apply()
        val stateLabel = if (req.enabled) "ON" else "OFF"
        ServerConsole.log(LogCategory.SERVER, "LLM auto-load on server start set to $stateLabel via Web UI.")
        call.respond(AdminOkResponse(ok = true, message = "Auto-load on server start: $stateLabel"))
    }
}

private suspend fun requireAdminPin(call: ApplicationCall): Boolean {
    val presented = AdminPinStore.extractPin(
        xAdminPinHeader = call.request.headers["X-Admin-Pin"],
        authorizationHeader = call.request.headers[HttpHeaders.Authorization]
    )
    if (AdminPinStore.verify(presented)) return true
    call.respond(
        HttpStatusCode.Unauthorized,
        OaiErrorBody(OaiError("Invalid or missing Admin PIN. Send header 'X-Admin-Pin: <pin>'.", "authentication_error"))
    )
    return false
}
