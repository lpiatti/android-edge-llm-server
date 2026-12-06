package com.edge.llm.server.edge

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.edge.llm.server.util.LogCategory
import com.edge.llm.server.util.ServerConsole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.nio.LongBuffer
import kotlin.math.exp

@Serializable
data class RerankDocument(val text: String)

@Serializable
data class RerankResultItem(
    val index: Int,
    val relevance_score: Double,
    val document: RerankDocument? = null
)

/**
 * Pure-Kotlin scoring & ranking helpers for Cross-Encoder reranking (JVM-testable).
 */
object RerankMath {
    fun sigmoid(x: Double): Double {
        return if (x >= 0.0) {
            val z = exp(-x)
            1.0 / (1.0 + z)
        } else {
            val z = exp(x)
            z / (1.0 + z)
        }
    }

    fun rankScores(
        documents: List<String>,
        rawLogits: List<Double>,
        topN: Int?,
        returnDocuments: Boolean
    ): List<RerankResultItem> {
        require(documents.size == rawLogits.size) { "Documents/logits size mismatch" }
        val sorted = documents.indices.map { idx ->
            RerankResultItem(
                index = idx,
                relevance_score = sigmoid(rawLogits[idx]),
                document = if (returnDocuments) RerankDocument(documents[idx]) else null
            )
        }.sortedByDescending { it.relevance_score }

        return if (topN != null && topN > 0 && topN < sorted.size) {
            sorted.take(topN)
        } else {
            sorted
        }
    }
}

/**
 * Selectable CPU-based ONNX Cross-Encoder reranker (independent from the LLM RequestQueue).
 * Supports standard HuggingFace sequence-classification ONNX exports such as
 * `Xenova/ms-marco-MiniLM-L-6-v2` and `Xenova/bge-reranker-base`.
 */
object OnnxRerankerEngine {

    private val mutex = Mutex()

    @Volatile private var env: OrtEnvironment? = null
    @Volatile private var session: OrtSession? = null
    @Volatile private var tokenizer: WordPieceTokenizer? = null

    @Volatile var isLoaded: Boolean = false
        private set

    @Volatile var activeModelName: String? = null
        private set

    @Volatile var activeModelDir: String? = null
        private set

    @Volatile var lastError: String? = null
        private set

    suspend fun load(modelDir: File): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                if (!modelDir.exists() || !modelDir.isDirectory) {
                    throw IllegalArgumentException("ONNX reranker directory not found: ${modelDir.absolutePath}")
                }
                val onnxFiles = modelDir.listFiles { f -> f.isFile && f.name.endsWith(".onnx", ignoreCase = true) }
                    ?.sortedBy { it.name.lowercase() }
                    .orEmpty()
                val onnxFile = onnxFiles.firstOrNull()
                    ?: throw IllegalArgumentException("No .onnx file found inside ${modelDir.name}")

                val loadedTokenizer = WordPieceTokenizer.fromDirectory(modelDir)
                closeSessionLocked()

                val ortEnv = env ?: OrtEnvironment.getEnvironment().also { env = it }
                val opts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(4)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                }
                val newSession = ortEnv.createSession(onnxFile.absolutePath, opts)

                session = newSession
                tokenizer = loadedTokenizer
                activeModelName = modelDir.name
                activeModelDir = modelDir.absolutePath
                lastError = null

                // Verify sequence-classification output shape with a synthetic probe pair
                scorePairLocked(ortEnv, newSession, loadedTokenizer, "test", "test")
                isLoaded = true

                ServerConsole.log(
                    LogCategory.ENGINE,
                    "ONNX Reranker: Loaded '${modelDir.name}' (${onnxFile.name})."
                )
                true
            } catch (e: Exception) {
                closeSessionLocked()
                lastError = e.message ?: e.toString()
                ServerConsole.log(LogCategory.ENGINE, "ONNX Reranker ERROR: $lastError")
                throw e
            }
        }
    }

    suspend fun rerank(
        query: String,
        documents: List<String>,
        topN: Int? = null,
        returnDocuments: Boolean = true
    ): List<RerankResultItem> = withContext(Dispatchers.Default) {
        if (documents.isEmpty()) return@withContext emptyList()
        mutex.withLock {
            val ortEnv = env
            val activeSession = session
            val activeTok = tokenizer
            if (!isLoaded || ortEnv == null || activeSession == null || activeTok == null) {
                throw IllegalStateException("No ONNX reranker model loaded. Download or load one from Web UI (/ui -> Reranker).")
            }
            val rawLogits = documents.map { doc ->
                scorePairLocked(ortEnv, activeSession, activeTok, query, doc)
            }
            RerankMath.rankScores(documents, rawLogits, topN, returnDocuments)
        }
    }

    suspend fun unload() = withContext(Dispatchers.IO) {
        mutex.withLock {
            closeSessionLocked()
            ServerConsole.log(LogCategory.ENGINE, "ONNX Reranker: Unloaded.")
        }
    }

    private fun closeSessionLocked() {
        try {
            session?.close()
        } catch (_: Exception) {}
        session = null
        tokenizer = null
        isLoaded = false
        activeModelName = null
        activeModelDir = null
    }

    private fun scorePairLocked(
        ortEnv: OrtEnvironment,
        ortSession: OrtSession,
        tok: WordPieceTokenizer,
        query: String,
        document: String
    ): Double {
        val tokenized = tok.tokenizePair(query, document, maxLength = 512)
        val seqLen = tokenized.inputIds.size.toLong()
        val shape = longArrayOf(1L, seqLen)

        val inputs = LinkedHashMap<String, OnnxTensor>()
        try {
            val inputNames = ortSession.inputNames
            if ("input_ids" in inputNames) {
                inputs["input_ids"] = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(tokenized.inputIds), shape)
            } else {
                val firstInput = inputNames.firstOrNull() ?: throw IllegalStateException("ONNX reranker model has no inputs")
                inputs[firstInput] = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(tokenized.inputIds), shape)
            }
            if ("attention_mask" in inputNames) {
                inputs["attention_mask"] = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(tokenized.attentionMask), shape)
            }
            if ("token_type_ids" in inputNames) {
                inputs["token_type_ids"] = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(tokenized.tokenTypeIds), shape)
            }

            ortSession.run(inputs).use { result ->
                val logitsIdx = result.indexOfFirstOrNull("logits") ?: 0
                return extractScore(result[logitsIdx].value)
            }
        } finally {
            inputs.values.forEach { tensor ->
                try { tensor.close() } catch (_: Exception) {}
            }
        }
    }

    private fun OrtSession.Result.indexOfFirstOrNull(name: String): Int? {
        for ((idx, entry) in this.withIndex()) {
            if (entry.key == name) return idx
        }
        return null
    }

    private fun extractScore(raw: Any?): Double {
        return when (raw) {
            is Array<*> -> {
                val first = raw.firstOrNull() as? FloatArray
                    ?: throw IllegalStateException("Unsupported ONNX reranker output shape: ${raw.javaClass.simpleName}")
                when {
                    first.isEmpty() -> throw IllegalStateException("ONNX reranker returned empty logits")
                    first.size == 1 -> first[0].toDouble()
                    else -> (first[1] - first[0]).toDouble()
                }
            }
            is FloatArray -> {
                when {
                    raw.isEmpty() -> throw IllegalStateException("ONNX reranker returned empty logits")
                    raw.size == 1 -> raw[0].toDouble()
                    else -> (raw[1] - raw[0]).toDouble()
                }
            }
            else -> throw IllegalStateException("Unsupported ONNX reranker output type: ${raw?.javaClass?.simpleName}")
        }
    }
}
