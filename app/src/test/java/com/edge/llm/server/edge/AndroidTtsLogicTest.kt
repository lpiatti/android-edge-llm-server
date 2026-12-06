package com.edge.llm.server.edge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidTtsLogicTest {

    @Test
    fun `clamps speed and pitch safely`() {
        assertEquals(1.0f, TtsRequestHelper.normalizeSpeed(null), 1e-6f)
        assertEquals(0.25f, TtsRequestHelper.normalizeSpeed(0.05), 1e-6f)
        assertEquals(4.0f, TtsRequestHelper.normalizeSpeed(10.0), 1e-6f)

        assertEquals(1.0f, TtsRequestHelper.normalizePitch(null), 1e-6f)
        assertEquals(0.5f, TtsRequestHelper.normalizePitch(0.1), 1e-6f)
        assertEquals(2.0f, TtsRequestHelper.normalizePitch(5.0), 1e-6f)
    }

    @Test
    fun `resolves locale tags and ignores OpenAI voice aliases`() {
        assertEquals("it-IT", TtsRequestHelper.resolveLocaleTag(null, "alloy"))
        assertEquals("it-IT", TtsRequestHelper.resolveLocaleTag("it", null))
        assertEquals("en-US", TtsRequestHelper.resolveLocaleTag("en_US", null))
        assertEquals("en-US", TtsRequestHelper.resolveLocaleTag(null, "en"))
    }

    @Test
    fun `validates WAV RIFF WAVE header`() {
        val wav = ByteArray(44)
        wav[0] = 'R'.code.toByte(); wav[1] = 'I'.code.toByte(); wav[2] = 'F'.code.toByte(); wav[3] = 'F'.code.toByte()
        wav[8] = 'W'.code.toByte(); wav[9] = 'A'.code.toByte(); wav[10] = 'V'.code.toByte(); wav[11] = 'E'.code.toByte()
        assertTrue(TtsRequestHelper.isValidWav(wav))
        assertFalse(TtsRequestHelper.isValidWav(ByteArray(12)))
    }
}
