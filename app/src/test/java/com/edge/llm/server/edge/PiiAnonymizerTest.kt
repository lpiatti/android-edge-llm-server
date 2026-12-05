package com.edge.llm.server.edge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PiiAnonymizerTest {

    @Test
    fun detectsAndReversesItalianPiiAndGeneralEntities() {
        val original = "Mario Rossi (CF RSSMRA85M01H501Z, P.IVA IT01234567897) ha email mario@example.it, " +
            "IBAN IT60X0542811101000000123456 e tel +39 347 123 4567 da IP 192.168.1.50."
        val ner = listOf(DetectedEntity("PER", "Mario Rossi", 0, 11, 0.96f, "onnx-ner"))

        val res = PiiAnonymizer.anonymize(original, nerEntities = ner)

        assertFalse(res.anonymizedText.contains("Mario Rossi"))
        assertFalse(res.anonymizedText.contains("RSSMRA85M01H501Z"))
        assertFalse(res.anonymizedText.contains("01234567897"))
        assertFalse(res.anonymizedText.contains("mario@example.it"))
        assertFalse(res.anonymizedText.contains("IT60X0542811101000000123456"))
        assertFalse(res.anonymizedText.contains("347 123 4567"))
        assertFalse(res.anonymizedText.contains("192.168.1.50"))
        assertTrue(res.anonymizedText.contains("[PER_1]"))
        assertTrue(res.anonymizedText.contains("[CF_1]"))
        assertTrue(res.anonymizedText.contains("[PIVA_1]"))
        assertTrue(res.anonymizedText.contains("[EMAIL_1]"))
        assertTrue(res.anonymizedText.contains("[IBAN_1]"))
        assertTrue(res.anonymizedText.contains("[PHONE_1]"))
        assertTrue(res.anonymizedText.contains("[IP_1]"))
        assertEquals("hybrid (rules + onnx-ner)", res.engine)

        val restored = PiiAnonymizer.deanonymize(res.anonymizedText, res.mapping)
        assertEquals(original, restored)
    }

    @Test
    fun reusesPlaceholderForRepeatedEntityAndPreservesExistingMapping() {
        val first = PiiAnonymizer.anonymize("Contatta anna@test.it per info.")
        val second = PiiAnonymizer.anonymize(
            text = "Scrivi ancora a anna@test.it oppure a luca@test.it.",
            existingMapping = first.mapping
        )

        assertTrue(second.anonymizedText.contains("[EMAIL_1]"))
        assertTrue(second.anonymizedText.contains("[EMAIL_2]"))
        assertEquals("anna@test.it", second.mapping["[EMAIL_1]"])
        assertEquals("luca@test.it", second.mapping["[EMAIL_2]"])
    }

    @Test
    fun ruleMatchWinsOverOverlappingNerEntity() {
        val text = "Email: mario@example.it"
        val emailStart = text.indexOf("mario@example.it")
        val nerOverlap = listOf(DetectedEntity("ORG", "mario@example.it", emailStart, text.length, 0.8f, "onnx-ner"))

        val res = PiiAnonymizer.anonymize(text, nerEntities = nerOverlap)
        assertEquals("Email: [EMAIL_1]", res.anonymizedText)
        assertEquals(1, res.entities.size)
        assertEquals("rules", res.entities.single().source)
    }

    @Test
    fun validatesChecksumsForIbanPartitaIvaAndLuhn() {
        assertTrue(PiiAnonymizer.isValidItalianPartitaIva("01234567897"))
        assertFalse(PiiAnonymizer.isValidItalianPartitaIva("01234567890"))
        assertFalse(PiiAnonymizer.isValidItalianPartitaIva("00000000000"))

        assertTrue(PiiAnonymizer.isValidIban("IT60X0542811101000000123456"))
        assertFalse(PiiAnonymizer.isValidIban("IT60X0542811101000000123457"))

        assertTrue(PiiAnonymizer.isValidLuhn("4532015112830366"))
        assertFalse(PiiAnonymizer.isValidLuhn("4532015112830367"))
    }

    @Test
    fun deanonymizeHandlesDoubleDigitIndicesWithoutPrefixCollision() {
        val mapping = LinkedHashMap<String, String>()
        mapping["[PER_1]"] = "Alice"
        mapping["[PER_10]"] = "Bob"
        val restored = PiiAnonymizer.deanonymize("[PER_10] greets [PER_1].", mapping)
        assertEquals("Bob greets Alice.", restored)
    }
}
