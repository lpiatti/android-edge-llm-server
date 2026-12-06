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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.LongBuffer
import kotlin.math.exp

/**
 * Selectable CPU-based ONNX Token-Classification NER engine for PII anonymization.
 * Complements deterministic Italian regex/checksum rules with learned person/org/location detection.
 */
object OnnxNerEngine {

    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Volatile private var env: OrtEnvironment? = null
    @Volatile private var session: OrtSession? = null
    @Volatile private var tokenizer: WordPieceTokenizer? = null
    @Volatile private var id2label: Map<Int, String> = emptyMap()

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
                    throw IllegalArgumentException("ONNX NER directory not found: ${modelDir.absolutePath}")
                }
                val onnxFile = modelDir.listFiles { f -> f.isFile && f.name.endsWith(".onnx", ignoreCase = true) }
                    ?.sortedBy { it.name.lowercase() }
                    ?.firstOrNull()
                    ?: throw IllegalArgumentException("No .onnx file found inside ${modelDir.name}")

                val configFile = File(modelDir, "config.json")
                if (!configFile.exists()) {
                    throw IllegalArgumentException("NER model requires config.json with id2label mapping in ${modelDir.name}")
                }
                val parsedLabels = parseId2Label(configFile.readText(Charsets.UTF_8))
                if (parsedLabels.isEmpty()) {
                    throw IllegalArgumentException("config.json in ${modelDir.name} does not contain id2label")
                }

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
                id2label = parsedLabels
                activeModelName = modelDir.name
                activeModelDir = modelDir.absolutePath
                lastError = null
                isLoaded = true

                ServerConsole.log(
                    LogCategory.ENGINE,
                    "ONNX NER: Loaded '${modelDir.name}' (${parsedLabels.size} labels)."
                )
                true
            } catch (e: Exception) {
                closeSessionLocked()
                lastError = e.message ?: e.toString()
                ServerConsole.log(LogCategory.ENGINE, "ONNX NER ERROR: $lastError")
                throw e
            }
        }
    }

    suspend fun detectEntities(text: String): List<DetectedEntity> = withContext(Dispatchers.Default) {
        if (text.isBlank() || !isLoaded) return@withContext emptyList()
        mutex.withLock {
            val ortEnv = env ?: return@withContext emptyList()
            val activeSession = session ?: return@withContext emptyList()
            val activeTok = tokenizer ?: return@withContext emptyList()
            val labels = id2label
            if (labels.isEmpty()) return@withContext emptyList()

            val tokenized = activeTok.tokenize(text, maxLength = 512)
            val seqLen = tokenized.inputIds.size.toLong()
            val shape = longArrayOf(1L, seqLen)

            val inputs = LinkedHashMap<String, OnnxTensor>()
            try {
                val inputNames = activeSession.inputNames
                if ("input_ids" in inputNames) {
                    inputs["input_ids"] = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(tokenized.inputIds), shape)
                } else {
                    val firstInput = inputNames.firstOrNull() ?: return@withContext emptyList()
                    inputs[firstInput] = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(tokenized.inputIds), shape)
                }
                if ("attention_mask" in inputNames) {
                    inputs["attention_mask"] = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(tokenized.attentionMask), shape)
                }
                if ("token_type_ids" in inputNames) {
                    inputs["token_type_ids"] = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(tokenized.tokenTypeIds), shape)
                }

                activeSession.run(inputs).use { result ->
                    @Suppress("UNCHECKED_CAST")
                    val logits3d = result[0].value as? Array<Array<FloatArray>> ?: return@withContext emptyList()
                    val logits = logits3d.firstOrNull() ?: return@withContext emptyList()
                    decodeBioTags(text, tokenized.tokenSpans, logits, labels)
                }
            } finally {
                inputs.values.forEach { t ->
                    try { t.close() } catch (_: Exception) {}
                }
            }
        }
    }

    suspend fun unload() = withContext(Dispatchers.IO) {
        mutex.withLock {
            closeSessionLocked()
            ServerConsole.log(LogCategory.ENGINE, "ONNX NER: Unloaded.")
        }
    }

    private fun closeSessionLocked() {
        try {
            session?.close()
        } catch (_: Exception) {}
        session = null
        tokenizer = null
        id2label = emptyMap()
        isLoaded = false
        activeModelName = null
        activeModelDir = null
    }

    private fun parseId2Label(configText: String): Map<Int, String> {
        val root = json.parseToJsonElement(configText).jsonObject
        val id2labelObj = root["id2label"] as? JsonObject ?: return emptyMap()
        val out = LinkedHashMap<Int, String>()
        for ((k, v) in id2labelObj) {
            val id = k.toIntOrNull() ?: continue
            val label = v.jsonPrimitive.contentOrNull ?: continue
            out[id] = label
        }
        return out
    }

    private fun decodeBioTags(
        text: String,
        spans: List<TextSpan?>,
        logits: Array<FloatArray>,
        labels: Map<Int, String>
    ): List<DetectedEntity> {
        val entities = mutableListOf<DetectedEntity>()
        var currentLabel: String? = null
        var currentStart = -1
        var currentEnd = -1
        var scoreSum = 0.0
        var scoreCount = 0

        fun flush() {
            val lbl = currentLabel
            if (lbl != null && currentStart >= 0 && currentEnd > currentStart && currentEnd <= text.length) {
                val snippet = text.substring(currentStart, currentEnd).trim()
                if (snippet.isNotEmpty()) {
                    entities.add(
                        DetectedEntity(
                            label = normalizeLabel(lbl),
                            text = text.substring(currentStart, currentEnd),
                            start = currentStart,
                            end = currentEnd,
                            confidence = (scoreSum / scoreCount.coerceAtLeast(1)).toFloat(),
                            source = "onnx-ner"
                        )
                    )
                }
            }
            currentLabel = null
            currentStart = -1
            currentEnd = -1
            scoreSum = 0.0
            scoreCount = 0
        }

        val count = minOf(spans.size, logits.size)
        for (i in 0 until count) {
            val span = spans[i] ?: continue
            val (bestIdx, prob) = argmaxSoftmax(logits[i])
            val rawLabel = labels[bestIdx] ?: "O"
            if (rawLabel == "O" || rawLabel == "LABEL_0" || prob < 0.45f) {
                flush()
                continue
            }

            val prefix = if (rawLabel.length > 2 && rawLabel[1] == '-') rawLabel.substring(0, 2).uppercase() else ""
            val baseType = if (prefix.isNotEmpty()) rawLabel.substring(2) else rawLabel

            if (prefix == "B-" || prefix == "U-" || prefix == "S-") {
                flush()
                currentLabel = baseType
                currentStart = span.start
                currentEnd = span.end
                scoreSum = prob.toDouble()
                scoreCount = 1
                if (prefix == "U-" || prefix == "S-") flush()
            } else if (prefix == "I-" || prefix == "L-" || prefix == "E-") {
                if (currentLabel != null && normalizeLabel(currentLabel!!) == normalizeLabel(baseType) && span.start <= currentEnd + 2) {
                    currentEnd = maxOf(currentEnd, span.end)
                    scoreSum += prob.toDouble()
                    scoreCount++
                } else {
                    flush()
                    currentLabel = baseType
                    currentStart = span.start
                    currentEnd = span.end
                    scoreSum = prob.toDouble()
                    scoreCount = 1
                }
                if (prefix == "L-" || prefix == "E-") flush()
            } else {
                // Non-BIO tag (e.g. PER directly)
                if (currentLabel != null && normalizeLabel(currentLabel!!) == normalizeLabel(baseType) && span.start <= currentEnd + 2) {
                    currentEnd = maxOf(currentEnd, span.end)
                    scoreSum += prob.toDouble()
                    scoreCount++
                } else {
                    flush()
                    currentLabel = baseType
                    currentStart = span.start
                    currentEnd = span.end
                    scoreSum = prob.toDouble()
                    scoreCount = 1
                }
            }
        }
        flush()
        return entities
    }

    private fun argmaxSoftmax(scores: FloatArray): Pair<Int, Float> {
        if (scores.isEmpty()) return 0 to 0f
        var maxIdx = 0
        var maxVal = scores[0]
        for (i in 1 until scores.size) {
            if (scores[i] > maxVal) {
                maxVal = scores[i]
                maxIdx = i
            }
        }
        var sumExp = 0.0
        for (v in scores) sumExp += exp((v - maxVal).toDouble())
        val prob = (1.0 / sumExp.coerceAtLeast(1e-9)).toFloat()
        return maxIdx to prob
    }

    private fun normalizeLabel(raw: String): String = when (raw.uppercase()) {
        "PERSON", "PER" -> "PER"
        "ORGANIZATION", "ORG" -> "ORG"
        "LOCATION", "LOC", "GPE" -> "LOC"
        else -> raw.uppercase()
    }
}
