package com.edge.llm.server.edge

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class OcrInputParserTest {

    @Test
    fun `decodes raw and data-url base64 payloads`() {
        val raw = byteArrayOf(1, 2, 3, 4)
        val b64 = java.util.Base64.getEncoder().encodeToString(raw)

        assertArrayEquals(raw, OcrInputParser.decodeImageBase64(b64))
        assertArrayEquals(raw, OcrInputParser.decodeImageBase64("data:image/png;base64, \n$b64\n"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects empty payload`() {
        OcrInputParser.decodeImageBase64("   ")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects malformed base64`() {
        OcrInputParser.decodeImageBase64("not-valid-b64!!!")
    }
}
