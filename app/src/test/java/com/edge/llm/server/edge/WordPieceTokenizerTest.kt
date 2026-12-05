package com.edge.llm.server.edge

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WordPieceTokenizerTest {

    @Test
    fun wordPieceSplitsSubwordsAndTracksOffsets() {
        val vocab = listOf("[PAD]", "[UNK]", "[CLS]", "[SEP]", "hello", "play", "##ing", "!", "world")
        val tok = WordPieceTokenizer.fromVocabLines(vocab, doLowerCaseOverride = true)

        val text = "Hello playing!"
        val out = tok.tokenize(text, maxLength = 16)

        // [CLS]=2, hello=4, play=5, ##ing=6, !=7, [SEP]=3
        assertArrayEquals(longArrayOf(2L, 4L, 5L, 6L, 7L, 3L), out.inputIds)
        assertArrayEquals(longArrayOf(1L, 1L, 1L, 1L, 1L, 1L), out.attentionMask)
        assertNull(out.tokenSpans[0])
        assertEquals("Hello", text.substring(out.tokenSpans[1]!!.start, out.tokenSpans[1]!!.end))
        assertEquals("playing", text.substring(out.tokenSpans[2]!!.start, out.tokenSpans[2]!!.end))
        assertEquals("playing", text.substring(out.tokenSpans[3]!!.start, out.tokenSpans[3]!!.end))
        assertEquals("!", text.substring(out.tokenSpans[4]!!.start, out.tokenSpans[4]!!.end))
        assertNull(out.tokenSpans[5])
    }

    @Test
    fun tokenizerJsonSentencePieceStyleWorksAndTruncates() {
        val json = """
        {
          "normalizer": {"type": "Lowercase"},
          "model": {
            "vocab": {
              "<s>": 0,
              "<pad>": 1,
              "</s>": 2,
              "<unk>": 3,
              "\u2581ciao": 4,
              "\u2581mondo": 5,
              "\u2581extra": 6
            }
          }
        }
        """.trimIndent()
        val tok = WordPieceTokenizer.fromTokenizerJson(json)

        val out = tok.tokenize("Ciao mondo extra", maxLength = 4)
        // Truncated to maxLength=4: <s>, _ciao, _mondo, </s>
        assertArrayEquals(longArrayOf(0L, 4L, 5L, 2L), out.inputIds)
        assertEquals(4, out.attentionMask.size)
    }
}
