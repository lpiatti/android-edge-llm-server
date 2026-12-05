package com.edge.llm.server.edge

import kotlinx.serialization.Serializable

@Serializable
data class DetectedEntity(
    val label: String,
    val text: String,
    val start: Int,
    val end: Int,
    val confidence: Float = 1.0f,
    val source: String = "rules"
)

data class AnonymizationResult(
    val anonymizedText: String,
    val mapping: Map<String, String>,
    val entities: List<DetectedEntity>,
    val engine: String
)

/**
 * Hybrid reversible PII anonymizer (Italian + general PII).
 *
 * - Always-on deterministic layer (zero RAM): Codice Fiscale, Partita IVA (with checksum),
 *   IBAN (with mod-97 checksum), Email, Phone, Credit Card (Luhn), IPv4.
 * - Optional ONNX NER layer: merges person/organization/location spans when an ONNX NER model is loaded.
 * - Pure Kotlin core so it can be unit-tested on the JVM without Android dependencies.
 */
object PiiAnonymizer {

    private val CF_REGEX = Regex(
        """\b[A-Z]{6}[0-9LMNPQRSTUV]{2}[ABCDEHLMPRST][0-9LMNPQRSTUV]{2}[A-Z][0-9LMNPQRSTUV]{3}[A-Z]\b""",
        RegexOption.IGNORE_CASE
    )
    private val PIVA_LABELED_REGEX = Regex(
        """(?i)(?:p\.?\s*iva|partita\s+iva|vat(?:\s+id)?)\s*[:#]?\s*(?:IT\s*)?(\d{11})\b"""
    )
    private val PIVA_IT_PREFIX_REGEX = Regex("""\bIT(\d{11})\b""", RegexOption.IGNORE_CASE)
    private val IBAN_REGEX = Regex("""\b([A-Z]{2}\d{2}[A-Z0-9]{11,30})\b""", RegexOption.IGNORE_CASE)
    private val EMAIL_REGEX = Regex("""\b[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}\b""")
    private val CARD_REGEX = Regex("""(?<!\d)(?:\d[ \-]?){13,19}(?!\d)""")
    private val PHONE_INTL_REGEX = Regex("""(?:\+39|0039)[\s.\-]?(?:3\d{2}|0\d{1,3})[\s.\-]?\d{3}[\s.\-]?\d{3,5}""")
    private val PHONE_MOBILE_IT_REGEX = Regex("""\b3\d{2}[\s.\-]\d{3}[\s.\-]\d{4}\b""")
    private val IP_REGEX = Regex("""\b(?:(?:25[0-5]|2[0-4]\d|1?\d?\d)\.){3}(?:25[0-5]|2[0-4]\d|1?\d?\d)\b""")

    fun detectDeterministic(text: String): List<DetectedEntity> {
        if (text.isEmpty()) return emptyList()
        val found = mutableListOf<DetectedEntity>()

        CF_REGEX.findAll(text).forEach { m ->
            found.add(DetectedEntity("CF", m.value, m.range.first, m.range.last + 1, 1.0f, "rules"))
        }

        PIVA_LABELED_REGEX.findAll(text).forEach { m ->
            val digitsGroup = m.groups[1] ?: return@forEach
            val digits = digitsGroup.value
            if (isValidItalianPartitaIva(digits)) {
                val hasItPrefix = digitsGroup.range.first >= 2 &&
                    text.substring(digitsGroup.range.first - 2, digitsGroup.range.first).equals("IT", ignoreCase = true)
                val start = if (hasItPrefix) digitsGroup.range.first - 2 else digitsGroup.range.first
                val end = digitsGroup.range.last + 1
                found.add(DetectedEntity("PIVA", text.substring(start, end), start, end, 1.0f, "rules"))
            }
        }

        PIVA_IT_PREFIX_REGEX.findAll(text).forEach { m ->
            val digits = m.groups[1]?.value ?: return@forEach
            if (isValidItalianPartitaIva(digits)) {
                found.add(DetectedEntity("PIVA", m.value, m.range.first, m.range.last + 1, 1.0f, "rules"))
            }
        }

        IBAN_REGEX.findAll(text).forEach { m ->
            val candidate = m.value.uppercase()
            if (isValidIban(candidate)) {
                found.add(DetectedEntity("IBAN", m.value, m.range.first, m.range.last + 1, 1.0f, "rules"))
            }
        }

        EMAIL_REGEX.findAll(text).forEach { m ->
            found.add(DetectedEntity("EMAIL", m.value, m.range.first, m.range.last + 1, 1.0f, "rules"))
        }

        CARD_REGEX.findAll(text).forEach { m ->
            val raw = m.value.trim()
            val digitsOnly = raw.filter { it.isDigit() }
            if (digitsOnly.length in 13..19 && isValidLuhn(digitsOnly)) {
                found.add(DetectedEntity("CARD", raw, m.range.first, m.range.first + raw.length, 0.99f, "rules"))
            }
        }

        PHONE_INTL_REGEX.findAll(text).forEach { m ->
            found.add(DetectedEntity("PHONE", m.value, m.range.first, m.range.last + 1, 0.98f, "rules"))
        }

        PHONE_MOBILE_IT_REGEX.findAll(text).forEach { m ->
            found.add(DetectedEntity("PHONE", m.value, m.range.first, m.range.last + 1, 0.95f, "rules"))
        }

        IP_REGEX.findAll(text).forEach { m ->
            found.add(DetectedEntity("IP", m.value, m.range.first, m.range.last + 1, 0.95f, "rules"))
        }

        return found
    }

    fun anonymize(
        text: String,
        nerEntities: List<DetectedEntity> = emptyList(),
        existingMapping: Map<String, String> = emptyMap()
    ): AnonymizationResult {
        val ruleEntities = detectDeterministic(text)
        val merged = mergeNonOverlapping(ruleEntities, nerEntities)
        val engineName = if (nerEntities.isNotEmpty()) "hybrid (rules + onnx-ner)" else "rules"

        if (merged.isEmpty()) {
            return AnonymizationResult(text, existingMapping.toMap(), emptyList(), engineName)
        }

        val mapping = LinkedHashMap<String, String>(existingMapping)
        val valueToPlaceholder = LinkedHashMap<String, String>()
        val labelCounters = HashMap<String, Int>()

        for ((placeholder, original) in existingMapping) {
            valueToPlaceholder[original] = placeholder
            val match = Regex("""^\[([A-Z0-9_]+)_(\d+)]$""").matchEntire(placeholder)
            if (match != null) {
                val lbl = match.groupValues[1]
                val num = match.groupValues[2].toIntOrNull() ?: 0
                labelCounters[lbl] = maxOf(labelCounters[lbl] ?: 0, num)
            }
        }

        val sb = StringBuilder(text.length)
        var cursor = 0
        for (entity in merged) {
            if (entity.start < cursor || entity.end > text.length) continue
            sb.append(text, cursor, entity.start)
            val original = text.substring(entity.start, entity.end)
            val placeholder = valueToPlaceholder[original] ?: run {
                val nextNum = (labelCounters[entity.label] ?: 0) + 1
                labelCounters[entity.label] = nextNum
                val created = "[${entity.label}_$nextNum]"
                valueToPlaceholder[original] = created
                mapping[created] = original
                created
            }
            sb.append(placeholder)
            cursor = entity.end
        }
        sb.append(text, cursor, text.length)

        return AnonymizationResult(
            anonymizedText = sb.toString(),
            mapping = mapping,
            entities = merged,
            engine = engineName
        )
    }

    fun deanonymize(text: String, mapping: Map<String, String>): String {
        if (text.isEmpty() || mapping.isEmpty()) return text
        var result = text
        // Longest placeholder key first to avoid partial prefix replacements (e.g. [PER_1] vs [PER_10])
        val ordered = mapping.entries.sortedByDescending { it.key.length }
        for ((placeholder, original) in ordered) {
            result = result.replace(placeholder, original)
        }
        return result
    }

    private fun mergeNonOverlapping(
        ruleEntities: List<DetectedEntity>,
        nerEntities: List<DetectedEntity>
    ): List<DetectedEntity> {
        val sortedRules = ruleEntities.sortedWith(compareBy<DetectedEntity> { it.start }.thenByDescending { it.end - it.start })
        val accepted = mutableListOf<DetectedEntity>()

        fun overlaps(candidate: DetectedEntity): Boolean =
            accepted.any { existing -> candidate.start < existing.end && candidate.end > existing.start }

        for (r in sortedRules) {
            if (!overlaps(r)) accepted.add(r)
        }

        val sortedNer = nerEntities.sortedWith(compareBy<DetectedEntity> { it.start }.thenByDescending { it.end - it.start })
        for (n in sortedNer) {
            if (n.end > n.start && !overlaps(n)) {
                accepted.add(n)
            }
        }

        return accepted.sortedBy { it.start }
    }

    /** Official Italian Partita IVA checksum (11 digits). */
    fun isValidItalianPartitaIva(digits: String): Boolean {
        if (digits.length != 11 || !digits.all { it.isDigit() }) return false
        if (digits == "00000000000") return false
        var sumEven = 0
        var sumOdd = 0
        for (i in 0 until 10) {
            val d = digits[i] - '0'
            if (i % 2 == 0) {
                sumEven += d
            } else {
                val doubled = d * 2
                sumOdd += if (doubled > 9) doubled - 9 else doubled
            }
        }
        val check = (10 - ((sumEven + sumOdd) % 10)) % 10
        return check == (digits[10] - '0')
    }

    /** ISO 13616 mod-97 IBAN validation. */
    fun isValidIban(iban: String): Boolean {
        val clean = iban.replace(" ", "").uppercase()
        if (clean.length < 15 || clean.length > 34) return false
        if (!clean[0].isLetter() || !clean[1].isLetter() || !clean[2].isDigit() || !clean[3].isDigit()) return false
        val rearranged = clean.substring(4) + clean.substring(0, 4)
        var remainder = 0
        for (ch in rearranged) {
            when {
                ch.isDigit() -> remainder = (remainder * 10 + (ch - '0')) % 97
                ch in 'A'..'Z' -> {
                    val value = ch - 'A' + 10
                    remainder = (remainder * 10 + (value / 10)) % 97
                    remainder = (remainder * 10 + (value % 10)) % 97
                }
                else -> return false
            }
        }
        return remainder == 1
    }

    /** Standard Luhn checksum for payment card numbers. */
    fun isValidLuhn(digits: String): Boolean {
        if (digits.length < 13 || !digits.all { it.isDigit() }) return false
        var sum = 0
        var alternate = false
        for (i in digits.length - 1 downTo 0) {
            var n = digits[i] - '0'
            if (alternate) {
                n *= 2
                if (n > 9) n -= 9
            }
            sum += n
            alternate = !alternate
        }
        return sum % 10 == 0
    }
}
