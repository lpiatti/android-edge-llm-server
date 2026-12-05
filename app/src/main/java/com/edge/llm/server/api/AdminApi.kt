package com.edge.llm.server.api

import android.content.Context
import com.edge.llm.server.edge.OnnxEmbeddingEngine
import com.edge.llm.server.edge.OnnxNerEngine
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
    val error: String?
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
    val anonymizer_mode: String
)

@Serializable
private data class AdminStatusResponse(
    val app_version: String,
    val uptime_seconds: Long,
    val bind_host: String,
    val api_key_enabled: Boolean,
    val llm: AdminLlmStatus,
    val ram: AdminRamStatus,
    val stats: AdminStatsStatus,
    val edge: AdminEdgeStatus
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
private data class AdminLogsResponse(
    val entries: List<AdminLogItem>
)

@Serializable
private data class AdminOnnxLoadRequest(
    val dir_path: String
)

@Serializable
private data class AdminOnnxEmbeddingLoadResponse(
    val ok: Boolean,
    val model: String?,
    val dimension: Int
)

@Serializable
private data class AdminPinChangeRequest(
    val new_pin: String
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
        val rt = Runtime.getRuntime()
        val jvmUsedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
        val jvmMaxMb = rt.maxMemory() / (1024 * 1024)
        val queue = queueProvider()

        call.respond(
            AdminStatusResponse(
                app_version = appVersion,
                uptime_seconds = (System.currentTimeMillis() - startTimeMs) / 1000L,
                bind_host = LlmServerService.activeBindHost,
                api_key_enabled = ApiKeyStore.isEnabled,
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
                    error = ModelManager.loadingError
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
                    anonymizer_mode = if (OnnxNerEngine.isLoaded) "hybrid (rules + onnx-ner)" else "rules (deterministic)"
                )
            )
        )
    }

    get("/admin/models") {
        if (!requireAdminPin(call)) return@get
        val llms = ModelManager.listLocalModels().map { f ->
            AdminLlmModelItem(
                name = f.name,
                path = f.absolutePath,
                size_bytes = f.length(),
                size_mb = f.length() / (1024 * 1024)
            )
        }
        val onnx = ModelManager.listOnnxModels().map { d ->
            AdminOnnxModelItem(
                name = d.name,
                dir_path = d.dirPath,
                onnx_file_path = d.onnxFilePath,
                size_bytes = d.sizeBytes,
                has_tokenizer = d.hasTokenizer,
                tokenizer_type = d.tokenizerType,
                has_config = d.hasConfig,
                inferred_kind = d.inferredKind
            )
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

            val prefs = context.getSharedPreferences("llm_server_prefs", Context.MODE_PRIVATE)
            prefs.edit().apply {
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
                .edit()
                .putString("onnx_embedding_dir", req.dir_path)
                .apply()
            call.respond(
                AdminOnnxEmbeddingLoadResponse(
                    ok = true,
                    model = OnnxEmbeddingEngine.activeModelName,
                    dimension = OnnxEmbeddingEngine.embeddingDimension
                )
            )
        } catch (e: Exception) {
            call.respond(
                HttpStatusCode.BadRequest,
                OaiErrorBody(OaiError(e.message ?: "Failed to load ONNX embedding model", "invalid_request_error"))
            )
        }
    }

    post("/admin/onnx/embedding/unload") {
        if (!requireAdminPin(call)) return@post
        OnnxEmbeddingEngine.unload()
        context.getSharedPreferences("llm_server_prefs", Context.MODE_PRIVATE)
            .edit()
            .remove("onnx_embedding_dir")
            .apply()
        call.respond(AdminOkResponse(ok = true, message = "ONNX embedding model unloaded."))
    }

    post("/admin/onnx/ner/load") {
        if (!requireAdminPin(call)) return@post
        try {
            val req = call.receive<AdminOnnxLoadRequest>()
            OnnxNerEngine.load(File(req.dir_path))
            context.getSharedPreferences("llm_server_prefs", Context.MODE_PRIVATE)
                .edit()
                .putString("onnx_ner_dir", req.dir_path)
                .apply()
            call.respond(AdminOkResponse(ok = true, message = "Loaded NER model: ${OnnxNerEngine.activeModelName}"))
        } catch (e: Exception) {
            call.respond(
                HttpStatusCode.BadRequest,
                OaiErrorBody(OaiError(e.message ?: "Failed to load ONNX NER model", "invalid_request_error"))
            )
        }
    }

    post("/admin/onnx/ner/unload") {
        if (!requireAdminPin(call)) return@post
        OnnxNerEngine.unload()
        context.getSharedPreferences("llm_server_prefs", Context.MODE_PRIVATE)
            .edit()
            .remove("onnx_ner_dir")
            .apply()
        call.respond(AdminOkResponse(ok = true, message = "ONNX NER model unloaded."))
    }

    post("/admin/settings/pin") {
        if (!requireAdminPin(call)) return@post
        try {
            val req = call.receive<AdminPinChangeRequest>()
            val validated = AdminPinStore.validatePinFormat(req.new_pin)
            AdminPinStore.pin = validated
            context.getSharedPreferences("llm_server_prefs", Context.MODE_PRIVATE)
                .edit()
                .putString("admin_pin", validated)
                .apply()
            ServerConsole.log(LogCategory.SERVER, "Admin PIN updated via Web UI.")
            call.respond(AdminOkResponse(ok = true, message = "Admin PIN updated."))
        } catch (e: Exception) {
            call.respond(
                HttpStatusCode.BadRequest,
                OaiErrorBody(OaiError(e.message ?: "Invalid PIN", "invalid_request_error"))
            )
        }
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
