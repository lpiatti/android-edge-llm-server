package com.edge.llm.server.edge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnnxRerankerMathTest {

    @Test
    fun `sigmoid handles extreme and zero logits cleanly`() {
        assertEquals(0.5, RerankMath.sigmoid(0.0), 1e-9)
        assertTrue(RerankMath.sigmoid(10.0) > 0.9999)
        assertTrue(RerankMath.sigmoid(-10.0) < 0.0001)
    }

    @Test
    fun `rankScores sorts descending respects topN and returnDocuments`() {
        val docs = listOf("irrelevant", "best match", "medium match")
        val logits = listOf(-4.0, 3.5, 0.2)

        val top2 = RerankMath.rankScores(docs, logits, topN = 2, returnDocuments = true)
        assertEquals(2, top2.size)
        assertEquals(1, top2[0].index)
        assertEquals("best match", top2[0].document?.text)
        assertEquals(2, top2[1].index)
        assertTrue(top2[0].relevance_score > top2[1].relevance_score)

        val noDocs = RerankMath.rankScores(docs, logits, topN = null, returnDocuments = false)
        assertEquals(3, noDocs.size)
        assertNull(noDocs[0].document)
    }
}
