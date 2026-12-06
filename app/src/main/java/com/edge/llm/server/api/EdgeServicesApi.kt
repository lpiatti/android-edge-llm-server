package com.edge.llm.server.api

import com.edge.llm.server.edge.DetectedEntity
import com.edge.llm.server.edge.OnnxEmbeddingEngine
import com.edge.llm.server.edge.OnnxNerEngine
import com.edge.llm.server.edge.PiiAnonymizer
import com.edge.llm.server.model.estimateTokens
import com.edge.llm.server.util.LogCategory
import com.edge.llm.server.util.ServerConsole
import com.edge.llm.server.util.ServerStats
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Serializable
private data class OaiEmbeddingRequest(
    val model: String? = null,
    val input: JsonElement
)

@Serializable
private data class OaiEmbeddingItem(
    @SerialName("object") val obj: String = "embedding",
    val index: Int,
    val embedding: List<Float>
)

@Serializable
private data class OaiEmbeddingUsage(
    val prompt_tokens: Int,
    val total_tokens: Int
)

@Serializable
private data class OaiEmbeddingResponse(
    @SerialName("object") val obj: String = "list",
    val data: List<OaiEmbeddingItem>,
    val model: String,
    val usage: OaiEmbeddingUsage
)

@Serializable
private data class OllamaEmbedRequest(
    val model: String? = null,
    val input: JsonElement
)

@Serializable
private data class OllamaEmbedResponse(
    val model: String,
    val embeddings: List<List<Float>>,
    val total_duration: Long
)

@Serializable
private data class OllamaLegacyEmbeddingsRequest(
    val model: String? = null,
    val prompt: String = ""
)

@Serializable
private data class OllamaLegacyEmbeddingsResponse(
    val embedding: List<Float>
)

@Serializable
private data class AnonymizeRequest(
    val text: String,
    val mapping: Map<String, String>? = null,
    val use_ner: Boolean = true
)

@Serializable
private data class AnonymizeResponse(
    val anonymized_text: String,
    val mapping: Map<String, String>,
    val entities: List<DetectedEntity>,
    val engine: String
)

@Serializable
private data class DeanonymizeRequest(
    val text: String,
    val mapping: Map<String, String>
)

@Serializable
private data class DeanonymizeResponse(
    val text: String
)

/**
 * Installs edge helper endpoints:
 * - POST /v1/embeddings (OpenAI-compatible)
 * - POST /api/embed & POST /api/embeddings (Ollama-compatible)
 * - POST /v1/anonymize & POST /v1/deanonymize (hybrid Italian rules + optional ONNX NER)
 */
fun Route.installEdgeServiceRoutes(
    openAiAuthorized: suspend (ApplicationCall) -> Boolean,
    ollamaAuthorized: suspend (ApplicationCall) -> Boolean
) {

    post("/v1/embeddings") {
        if (!openAiAuthorized(call)) return@post
        ServerStats.totalRequests++

        try {
            val req = call.receive<OaiEmbeddingRequest>()
            val texts = parseEmbeddingInput(req.input)
            if (texts.isEmpty()) {
                call.respond(
                    HttpStatusCode.BadRequest,
                    OaiErrorBody(OaiError("'input' must be a non-empty string or array of strings.", "invalid_request_error"))
                )
                return@post
            }
            if (!OnnxEmbeddingEngine.isLoaded) {
                call.respond(
                    HttpStatusCode.ServiceUnavailable,
                    OaiErrorBody(OaiError("No ONNX embedding model loaded. Download or load one from Web UI (/ui -> Embeddings).", "server_error"))
                )
                return@post
            }

            val start = System.currentTimeMillis()
            val vectors = OnnxEmbeddingEngine.embed(texts)
            val elapsedMs = System.currentTimeMillis() - start
            val tokens = texts.sumOf { estimateTokens(it) }
            val modelName = OnnxEmbeddingEngine.activeModelName ?: (req.model ?: "onnx-embedding")

            ServerConsole.log(LogCategory.SERVER, "<-- 200 /v1/embeddings (${texts.size} inputs, dim=${vectors.firstOrNull()?.size ?: 0}, ${elapsedMs}ms)")
            call.respond(
                OaiEmbeddingResponse(
                    data = vectors.mapIndexed { idx, vec ->
                        OaiEmbeddingItem(index = idx, embedding = vec.toList())
                    },
                    model = modelName,
                    usage = OaiEmbeddingUsage(prompt_tokens = tokens, total_tokens = tokens)
                )
            )
        } catch (e: Exception) {
            ServerConsole.log(LogCategory.SERVER, "ERROR /v1/embeddings: ${e.message}")
            call.respond(
                HttpStatusCode.BadRequest,
                OaiErrorBody(OaiError(e.message ?: "Failed to compute embeddings", "invalid_request_error"))
            )
        }
    }

    post("/api/embed") {
        if (!ollamaAuthorized(call)) return@post
        ServerStats.totalRequests++

        try {
            val req = call.receive<OllamaEmbedRequest>()
            val texts = parseEmbeddingInput(req.input)
            if (texts.isEmpty()) {
                call.respond(HttpStatusCode.BadRequest, OllamaError("'input' must be a non-empty string or array of strings."))
                return@post
            }
            if (!OnnxEmbeddingEngine.isLoaded) {
                call.respond(HttpStatusCode.ServiceUnavailable, OllamaError("No ONNX embedding model loaded. Load one in Web UI (/ui -> Embeddings)."))
                return@post
            }

            val start = System.currentTimeMillis()
            val vectors = OnnxEmbeddingEngine.embed(texts)
            val elapsedNs = (System.currentTimeMillis() - start) * 1_000_000L
            val modelName = OnnxEmbeddingEngine.activeModelName ?: (req.model ?: "onnx-embedding")

            ServerConsole.log(LogCategory.SERVER, "<-- 200 /api/embed (${texts.size} inputs, dim=${vectors.firstOrNull()?.size ?: 0})")
            call.respond(
                OllamaEmbedResponse(
                    model = modelName,
                    embeddings = vectors.map { it.toList() },
                    total_duration = elapsedNs
                )
            )
        } catch (e: Exception) {
            ServerConsole.log(LogCategory.SERVER, "ERROR /api/embed: ${e.message}")
            call.respond(HttpStatusCode.BadRequest, OllamaError(e.message ?: "Failed to compute embeddings"))
        }
    }

    post("/api/embeddings") {
        if (!ollamaAuthorized(call)) return@post
        ServerStats.totalRequests++

        try {
            val req = call.receive<OllamaLegacyEmbeddingsRequest>()
            if (req.prompt.isBlank()) {
                call.respond(HttpStatusCode.BadRequest, OllamaError("'prompt' must be non-empty."))
                return@post
            }
            if (!OnnxEmbeddingEngine.isLoaded) {
                call.respond(HttpStatusCode.ServiceUnavailable, OllamaError("No ONNX embedding model loaded. Load one in Web UI (/ui -> Embeddings)."))
                return@post
            }

            val vector = OnnxEmbeddingEngine.embed(listOf(req.prompt)).first()
            ServerConsole.log(LogCategory.SERVER, "<-- 200 /api/embeddings (dim=${vector.size})")
            call.respond(OllamaLegacyEmbeddingsResponse(embedding = vector.toList()))
        } catch (e: Exception) {
            ServerConsole.log(LogCategory.SERVER, "ERROR /api/embeddings: ${e.message}")
            call.respond(HttpStatusCode.BadRequest, OllamaError(e.message ?: "Failed to compute embeddings"))
        }
    }

    post("/v1/anonymize") {
        if (!openAiAuthorized(call)) return@post
        ServerStats.totalRequests++

        try {
            val req = call.receive<AnonymizeRequest>()
            val nerEntities = if (req.use_ner && OnnxNerEngine.isLoaded) {
                OnnxNerEngine.detectEntities(req.text)
            } else {
                emptyList()
            }
            val result = PiiAnonymizer.anonymize(
                text = req.text,
                nerEntities = nerEntities,
                existingMapping = req.mapping.orEmpty()
            )
            ServerConsole.log(LogCategory.SERVER, "<-- 200 /v1/anonymize (${result.entities.size} entities, engine=${result.engine})")
            call.respond(
                AnonymizeResponse(
                    anonymized_text = result.anonymizedText,
                    mapping = result.mapping,
                    entities = result.entities,
                    engine = result.engine
                )
            )
        } catch (e: Exception) {
            ServerConsole.log(LogCategory.SERVER, "ERROR /v1/anonymize: ${e.message}")
            call.respond(
                HttpStatusCode.BadRequest,
                OaiErrorBody(OaiError(e.message ?: "Anonymization failed", "invalid_request_error"))
            )
        }
    }

    post("/v1/deanonymize") {
        if (!openAiAuthorized(call)) return@post
        ServerStats.totalRequests++

        try {
            val req = call.receive<DeanonymizeRequest>()
            val restored = PiiAnonymizer.deanonymize(req.text, req.mapping)
            call.respond(DeanonymizeResponse(text = restored))
        } catch (e: Exception) {
            call.respond(
                HttpStatusCode.BadRequest,
                OaiErrorBody(OaiError(e.message ?: "Deanonymization failed", "invalid_request_error"))
            )
        }
    }
}

private fun parseEmbeddingInput(elem: JsonElement): List<String> = when (elem) {
    is JsonPrimitive -> listOfNotNull(elem.contentOrNull).filter { it.isNotEmpty() }
    is JsonArray -> elem.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.filter { it.isNotEmpty() }
    else -> emptyList()
}
