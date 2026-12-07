package com.edge.llm.server.edge

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.text.Normalizer

/** Character span in the original input text: [start] inclusive, [end] exclusive. */
data class TextSpan(val start: Int, val end: Int)

data class TokenizedInput(
    val inputIds: LongArray,
    val attentionMask: LongArray,
    val tokenTypeIds: LongArray,
    /** Original character span for each token ID (null for special tokens like [CLS]/[SEP]). */
    val tokenSpans: List<TextSpan?>
)

/**
 * Pure-Kotlin subword tokenizer supporting both:
 * - BERT-style WordPiece (`vocab.txt` or `tokenizer.json` with `##` continuations)
 * - SentencePiece/Unigram-style `▁` prefix vocabularies (e.g., `multilingual-e5`, `xlm-roberta` in `tokenizer.json`)
 */
class WordPieceTokenizer private constructor(
    private val vocab: Map<String, Int>,
    private val doLowerCase: Boolean,
    private val stripAccents: Boolean,
    private val isSentencePieceStyle: Boolean,
    private val clsToken: String,
    private val sepToken: String,
    private val unkToken: String
) {
    private val clsId: Int = vocab[clsToken] ?: 0
    private val sepId: Int = vocab[sepToken] ?: 0
    private val unkId: Int = vocab[unkToken] ?: 0

    companion object {
        private const val SPIECE_UNDERLINE = "\u2581"
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        fun fromDirectory(dir: File): WordPieceTokenizer {
            val vocabTxt = File(dir, "vocab.txt")
            if (vocabTxt.exists()) {
                val configLower = readDoLowerCaseFromConfig(File(dir, "tokenizer_config.json"))
                return fromVocabLines(vocabTxt.readLines(Charsets.UTF_8), configLower)
            }
            val tokenizerJson = File(dir, "tokenizer.json")
            if (tokenizerJson.exists()) {
                return fromTokenizerJson(tokenizerJson.readText(Charsets.UTF_8))
            }
            throw IllegalArgumentException("No vocab.txt or tokenizer.json found in ${dir.absolutePath}")
        }

        fun fromVocabLines(lines: List<String>, doLowerCaseOverride: Boolean? = null): WordPieceTokenizer {
            val vocab = LinkedHashMap<String, Int>(lines.size)
            lines.forEachIndexed { idx, raw ->
                val token = raw.trimEnd('\r', '\n')
                if (token.isNotEmpty() && !vocab.containsKey(token)) {
                    vocab[token] = idx
                }
            }
            return buildFromVocab(vocab, doLowerCaseOverride, stripAccentsOverride = null)
        }

        fun fromTokenizerJson(jsonText: String): WordPieceTokenizer {
            val root = json.parseToJsonElement(jsonText).jsonObject
            val model = root["model"]?.jsonObject
                ?: throw IllegalArgumentException("tokenizer.json missing 'model' object")
            val vocabElem = model["vocab"]
                ?: throw IllegalArgumentException("tokenizer.json missing 'model.vocab'")

            val vocab = LinkedHashMap<String, Int>()
            when (vocabElem) {
                is JsonObject -> {
                    for ((token, idElem) in vocabElem) {
                        val id = (idElem as? JsonPrimitive)?.intOrNull ?: continue
                        vocab[token] = id
                    }
                }
                is JsonArray -> {
                    vocabElem.forEachIndexed { idx, item ->
                        when (item) {
                            is JsonArray -> {
                                val token = item.firstOrNull()?.jsonPrimitive?.contentOrNull
                                if (token != null) vocab[token] = idx
                            }
                            is JsonPrimitive -> {
                                val token = item.contentOrNull
                                if (token != null) vocab[token] = idx
                            }
                            else -> Unit
                        }
                    }
                }
                else -> throw IllegalArgumentException("Unsupported model.vocab format in tokenizer.json")
            }

            // Detect normalizer flags if present
            val normalizer = root["normalizer"] as? JsonObject
            val lowerFlag = extractBoolFlag(normalizer, "lowercase")
            val stripFlag = extractBoolFlag(normalizer, "strip_accents")

            // Add added_tokens if missing from model.vocab
            (root["added_tokens"] as? JsonArray)?.forEach { added ->
                val obj = added as? JsonObject ?: return@forEach
                val content = obj["content"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                val id = obj["id"]?.jsonPrimitive?.intOrNull ?: return@forEach
                vocab.putIfAbsent(content, id)
            }

            return buildFromVocab(vocab, lowerFlag, stripFlag)
        }

        private fun buildFromVocab(
            vocab: Map<String, Int>,
            doLowerCaseOverride: Boolean?,
            stripAccentsOverride: Boolean?
        ): WordPieceTokenizer {
            val isSpiece = vocab.keys.any { it.startsWith(SPIECE_UNDERLINE) }
            val hasUpperWords = vocab.keys.any { it.length > 1 && !it.startsWith("[") && !it.startsWith("<") && it.any { c -> c.isUpperCase() } }
            val doLower = doLowerCaseOverride ?: !hasUpperWords

            val hasAccented = vocab.keys.any { tok -> tok.any { ch -> ch in "àèéìòùáíóúäöü" } }
            val stripAccents = stripAccentsOverride ?: (doLower && !hasAccented)

            val cls = when {
                vocab.containsKey("[CLS]") -> "[CLS]"
                vocab.containsKey("<s>") -> "<s>"
                else -> vocab.keys.firstOrNull() ?: "[CLS]"
            }
            val sep = when {
                vocab.containsKey("[SEP]") -> "[SEP]"
                vocab.containsKey("</s>") -> "</s>"
                else -> cls
            }
            val unk = when {
                vocab.containsKey("[UNK]") -> "[UNK]"
                vocab.containsKey("<unk>") -> "<unk>"
                else -> cls
            }

            return WordPieceTokenizer(
                vocab = vocab,
                doLowerCase = doLower,
                stripAccents = stripAccents,
                isSentencePieceStyle = isSpiece,
                clsToken = cls,
                sepToken = sep,
                unkToken = unk
            )
        }

        private fun readDoLowerCaseFromConfig(file: File): Boolean? {
            if (!file.exists()) return null
            return try {
                val obj = json.parseToJsonElement(file.readText(Charsets.UTF_8)).jsonObject
                obj["do_lower_case"]?.jsonPrimitive?.booleanOrNull
            } catch (_: Exception) {
                null
            }
        }

        private fun extractBoolFlag(normalizer: JsonObject?, key: String): Boolean? {
            if (normalizer == null) return null
            normalizer[key]?.let {
                if (it is JsonPrimitive) return it.booleanOrNull
            }
            (normalizer["normalizers"] as? JsonArray)?.forEach { item ->
                val obj = item as? JsonObject ?: return@forEach
                val type = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (key == "lowercase" && type.equals("Lowercase", ignoreCase = true)) return true
                if (key == "strip_accents" && type.equals("StripAccents", ignoreCase = true)) return true
                obj[key]?.let { if (it is JsonPrimitive) return it.booleanOrNull }
            }
            return null
        }
    }

    fun tokenize(text: String, maxLength: Int = 256): TokenizedInput {
        val ids = mutableListOf<Long>()
        val spans = mutableListOf<TextSpan?>()

        ids.add(clsId.toLong())
        spans.add(null)

        val maxBodyTokens = (maxLength - 2).coerceAtLeast(1)
        val preTokens = preTokenize(text)

        for (pt in preTokens) {
            if (ids.size - 1 >= maxBodyTokens) break
            val normalized = normalizeWord(pt.word)
            if (normalized.isEmpty()) continue

            val subIds = if (isSentencePieceStyle) {
                encodeSentencePieceWord(normalized)
            } else {
                encodeWordPieceWord(normalized)
            }

            for (subId in subIds) {
                if (ids.size - 1 >= maxBodyTokens) break
                ids.add(subId.toLong())
                spans.add(TextSpan(pt.start, pt.end))
            }
        }

        ids.add(sepId.toLong())
        spans.add(null)

        val len = ids.size
        return TokenizedInput(
            inputIds = ids.toLongArray(),
            attentionMask = LongArray(len) { 1L },
            tokenTypeIds = LongArray(len) { 0L },
            tokenSpans = spans
        )
    }

    /**
     * Tokenizes a (query, document) text pair for Cross-Encoder ONNX rerankers.
     * - BERT/WordPiece: `[CLS] query [SEP] doc [SEP]` with `tokenTypeIds` = `0` for query and `1` for doc.
     * - SentencePiece/RoBERTa (`<s>` / `</s>`): `<s> query </s> </s> doc </s>` with `tokenTypeIds` all `0`.
     */
    fun tokenizePair(query: String, document: String, maxLength: Int = 512): TokenizedInput {
        val queryTokens = encodeSegmentIds(query)
        val docTokens = encodeSegmentIds(document)

        val robertaStyle = (clsToken == "<s>" && sepToken == "</s>")
        val overhead = if (robertaStyle) 4 else 3
        val budget = (maxLength - overhead).coerceAtLeast(2)
        val queryLimit = minOf(queryTokens.size, budget / 2)
        val docLimit = minOf(docTokens.size, (budget - queryLimit).coerceAtLeast(0))

        val totalLen = overhead + queryLimit + docLimit
        val ids = LongArray(totalLen)
        val mask = LongArray(totalLen) { 1L }
        val types = LongArray(totalLen)
        val spans = MutableList<TextSpan?>(totalLen) { null }

        var idx = 0
        ids[idx] = clsId.toLong()
        types[idx++] = 0L

        for (i in 0 until queryLimit) {
            ids[idx] = queryTokens[i]
            types[idx++] = 0L
        }

        ids[idx] = sepId.toLong()
        types[idx++] = 0L

        if (robertaStyle) {
            ids[idx] = sepId.toLong()
            types[idx++] = 0L
        }

        val docType = if (robertaStyle) 0L else 1L
        for (i in 0 until docLimit) {
            ids[idx] = docTokens[i]
            types[idx++] = docType
        }

        ids[idx] = sepId.toLong()
        types[idx] = docType

        return TokenizedInput(
            inputIds = ids,
            attentionMask = mask,
            tokenTypeIds = types,
            tokenSpans = spans
        )
    }

    private fun encodeSegmentIds(text: String): List<Long> {
        val out = mutableListOf<Long>()
        for (pt in preTokenize(text)) {
            val normalized = normalizeWord(pt.word)
            if (normalized.isEmpty()) continue
            val subIds = if (isSentencePieceStyle) {
                encodeSentencePieceWord(normalized)
            } else {
                encodeWordPieceWord(normalized)
            }
            for (id in subIds) {
                out.add(id.toLong())
            }
        }
        return out
    }

    private data class PreToken(val word: String, val start: Int, val end: Int)

    private fun preTokenize(text: String): List<PreToken> {
        val out = mutableListOf<PreToken>()
        var i = 0
        val n = text.length
        while (i < n) {
            val ch = text[i]
            when {
                ch.isWhitespace() -> i++
                isPunctuation(ch) -> {
                    out.add(PreToken(text.substring(i, i + 1), i, i + 1))
                    i++
                }
                else -> {
                    val start = i
                    while (i < n && !text[i].isWhitespace() && !isPunctuation(text[i])) {
                        i++
                    }
                    out.add(PreToken(text.substring(start, i), start, i))
                }
            }
        }
        return out
    }

    private fun isPunctuation(ch: Char): Boolean {
        val cp = ch.code
        if ((cp in 33..47) || (cp in 58..64) || (cp in 91..96) || (cp in 123..126)) return true
        return Character.getType(ch).let {
            it == Character.CONNECTOR_PUNCTUATION.toInt() ||
                it == Character.DASH_PUNCTUATION.toInt() ||
                it == Character.START_PUNCTUATION.toInt() ||
                it == Character.END_PUNCTUATION.toInt() ||
                it == Character.OTHER_PUNCTUATION.toInt() ||
                it == Character.INITIAL_QUOTE_PUNCTUATION.toInt() ||
                it == Character.FINAL_QUOTE_PUNCTUATION.toInt()
        }
    }

    private fun normalizeWord(raw: String): String {
        var s = if (doLowerCase) raw.lowercase() else raw
        if (stripAccents) {
            val nfd = Normalizer.normalize(s, Normalizer.Form.NFD)
            val sb = StringBuilder(nfd.length)
            for (c in nfd) {
                if (Character.getType(c) != Character.NON_SPACING_MARK.toInt()) {
                    sb.append(c)
                }
            }
            s = sb.toString()
        }
        return s
    }

    private fun encodeWordPieceWord(word: String): List<Int> {
        if (word.length > 100) return listOf(unkId)
        val out = mutableListOf<Int>()
        var start = 0
        while (start < word.length) {
            var end = word.length
            var foundId: Int? = null
            while (start < end) {
                val sub = if (start == 0) word.substring(start, end) else "##" + word.substring(start, end)
                val id = vocab[sub]
                if (id != null) {
                    foundId = id
                    break
                }
                end--
            }
            if (foundId == null) {
                return listOf(unkId)
            }
            out.add(foundId)
            start = end
        }
        return out
    }

    private fun encodeSentencePieceWord(word: String): List<Int> {
        val prefixed = SPIECE_UNDERLINE + word
        val out = mutableListOf<Int>()
        var start = 0
        while (start < prefixed.length) {
            var end = prefixed.length
            var foundId: Int? = null
            while (start < end) {
                val sub = prefixed.substring(start, end)
                val id = vocab[sub]
                if (id != null) {
                    foundId = id
                    break
                }
                end--
            }
            if (foundId == null) {
                // Skip unknown character or emit unk
                if (out.isEmpty()) return listOf(unkId)
                out.add(unkId)
                start++
            } else {
                out.add(foundId)
                start = end
            }
        }
        return out
    }
}
