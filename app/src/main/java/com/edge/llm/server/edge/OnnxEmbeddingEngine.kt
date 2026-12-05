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
import java.io.File
import java.nio.LongBuffer
import kotlin.math.sqrt

/**
 * Selectable CPU-based ONNX embedding engine (independent from the LLM RequestQueue).
 * Supports standard HuggingFace-exported ONNX embedding models (e.g. multilingual-e5-small,
 * bge-small, all-MiniLM-L6-v2) with either `vocab.txt` or `tokenizer.json`.
 */
object OnnxEmbeddingEngine {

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

    @Volatile var embeddingDimension: Int = 0
        private set

    @Volatile var lastError: String? = null
        private set

    suspend fun load(modelDir: File): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                if (!modelDir.exists() || !modelDir.isDirectory) {
                    throw IllegalArgumentException("ONNX embedding directory not found: ${modelDir.absolutePath}")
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

                // Probe actual output dimension
                val probe = runSingleEmbeddingLocked(ortEnv, newSession, loadedTokenizer, "test")
                embeddingDimension = probe.size
                isLoaded = true

                ServerConsole.log(
                    LogCategory.ENGINE,
                    "ONNX Embeddings: Loaded '${modelDir.name}' (${onnxFile.name}, dim=$embeddingDimension)."
                )
                true
            } catch (e: Exception) {
                closeSessionLocked()
                lastError = e.message ?: e.toString()
                ServerConsole.log(LogCategory.ENGINE, "ONNX Embeddings ERROR: $lastError")
                throw e
            }
        }
    }

    suspend fun embed(texts: List<String>): List<FloatArray> = withContext(Dispatchers.Default) {
        if (texts.isEmpty()) return@withContext emptyList()
        mutex.withLock {
            val ortEnv = env
            val activeSession = session
            val activeTok = tokenizer
            if (!isLoaded || ortEnv == null || activeSession == null || activeTok == null) {
                throw IllegalStateException("No ONNX embedding model loaded. Load one via Web UI (/ui) or /admin/onnx/embedding/load.")
            }
            texts.map { text ->
                runSingleEmbeddingLocked(ortEnv, activeSession, activeTok, text)
            }
        }
    }

    suspend fun unload() = withContext(Dispatchers.IO) {
        mutex.withLock {
            closeSessionLocked()
            ServerConsole.log(LogCategory.ENGINE, "ONNX Embeddings: Unloaded.")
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
        embeddingDimension = 0
    }

    private fun runSingleEmbeddingLocked(
        ortEnv: OrtEnvironment,
        ortSession: OrtSession,
        tok: WordPieceTokenizer,
        text: String
    ): FloatArray {
        val tokenized = tok.tokenize(text, maxLength = 512)
        val seqLen = tokenized.inputIds.size.toLong()
        val shape = longArrayOf(1L, seqLen)

        val inputs = LinkedHashMap<String, OnnxTensor>()
        try {
            val inputNames = ortSession.inputNames
            if ("input_ids" in inputNames) {
                inputs["input_ids"] = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(tokenized.inputIds), shape)
            } else {
                val firstInput = inputNames.firstOrNull() ?: throw IllegalStateException("ONNX model has no inputs")
                inputs[firstInput] = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(tokenized.inputIds), shape)
            }
            if ("attention_mask" in inputNames) {
                inputs["attention_mask"] = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(tokenized.attentionMask), shape)
            }
            if ("token_type_ids" in inputNames) {
                inputs["token_type_ids"] = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(tokenized.tokenTypeIds), shape)
            }

            ortSession.run(inputs).use { result ->
                // Prefer explicit 2D sentence_embedding output if present, else pool first output
                val preferredIndex = result.indexOfFirstOrNull("sentence_embedding") ?: 0
                val rawValue = result[preferredIndex].value
                val vector = extractVector(rawValue, tokenized.attentionMask)
                return l2Normalize(vector)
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

    @Suppress("UNCHECKED_CAST")
    private fun extractVector(raw: Any?, mask: LongArray): FloatArray {
        return when (raw) {
            is Array<*> -> {
                val first = raw.firstOrNull()
                when (first) {
                    // 3D: [batch=1, seqLen, hidden] -> attention-masked mean pooling
                    is Array<*> -> {
                        val seq = first as Array<FloatArray>
                        if (seq.isEmpty()) return FloatArray(0)
                        val dim = seq[0].size
                        val pooled = FloatArray(dim)
                        var weightSum = 0f
                        for (t in seq.indices) {
                            val w = if (t < mask.size) mask[t].toFloat() else 1f
                            if (w > 0f) {
                                val vec = seq[t]
                                for (d in 0 until dim) {
                                    pooled[d] += vec[d] * w
                                }
                                weightSum += w
                            }
                        }
                        if (weightSum > 0f) {
                            for (d in 0 until dim) pooled[d] /= weightSum
                        }
                        pooled
                    }
                    // 2D: [batch=1, hidden]
                    is FloatArray -> first.copyOf()
                    else -> throw IllegalStateException("Unsupported ONNX embedding output shape: ${raw.javaClass.simpleName}")
                }
            }
            is FloatArray -> raw.copyOf()
            else -> throw IllegalStateException("Unsupported ONNX embedding output type: ${raw?.javaClass?.simpleName}")
        }
    }

    private fun l2Normalize(vec: FloatArray): FloatArray {
        if (vec.isEmpty()) return vec
        var sumSq = 0.0
        for (v in vec) sumSq += v * v
        val norm = sqrt(sumSq).toFloat()
        if (norm <= 1e-12f) return vec
        val out = FloatArray(vec.size)
        for (i in vec.indices) out[i] = vec[i] / norm
        return out
    }
}
