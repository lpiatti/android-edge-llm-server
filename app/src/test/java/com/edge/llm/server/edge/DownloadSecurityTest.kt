package com.edge.llm.server.edge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadSecurityTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `allows trusted HTTPS model and release domains`() {
        assertTrue(DownloadSecurity.isAllowedUrl("https://huggingface.co/Xenova/all-MiniLM-L6-v2/resolve/main/onnx/model_quantized.onnx"))
        assertTrue(DownloadSecurity.isAllowedUrl("https://cdn-lfs.hf.co/repos/abc/model.onnx"))
        assertTrue(DownloadSecurity.isAllowedUrl("https://github.com/lpiatti/android-edge-llm-server/releases/download/dev-latest/webui.zip"))
        assertTrue(DownloadSecurity.isAllowedUrl("https://objects.githubusercontent.com/github-production-release-asset/123"))
    }

    @Test
    fun `rejects non-https and untrusted hosts`() {
        assertFalse(DownloadSecurity.isAllowedUrl("http://huggingface.co/model.onnx"))
        assertFalse(DownloadSecurity.isAllowedUrl("file:///sdcard/Download/model.onnx"))
        assertFalse(DownloadSecurity.isAllowedUrl("https://evil.example.com/model.onnx"))
        assertFalse(DownloadSecurity.isAllowedUrl("https://huggingface.co.evil.com/model.onnx"))
        assertFalse(DownloadSecurity.isAllowedUrl("not a url"))
    }

    @Test
    fun `only attaches hf token to huggingface hosts`() {
        assertTrue(DownloadSecurity.shouldAttachHfToken("https://huggingface.co/litert-community/Gemma3-1B-IT/resolve/main/gemma3-1b-it-int4.litertlm"))
        assertTrue(DownloadSecurity.shouldAttachHfToken("https://hf.co/Xenova/all-MiniLM-L6-v2"))
        // Presigned LFS CDNs must NOT receive the Bearer token
        assertFalse(DownloadSecurity.shouldAttachHfToken("https://cdn-lfs.hf.co/something"))
        assertFalse(DownloadSecurity.shouldAttachHfToken("https://github.com/lpiatti/android-edge-llm-server/releases/download/dev-latest/webui.zip"))
        assertFalse(DownloadSecurity.shouldAttachHfToken("https://example.org/file.bin"))
    }

    @Test
    fun `accepts safe filenames and trims whitespace`() {
        assertEquals("model_quantized.onnx", DownloadSecurity.sanitizeFileName("model_quantized.onnx"))
        assertEquals("vocab.txt", DownloadSecurity.sanitizeFileName("  vocab.txt  "))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects slashes in filename`() {
        DownloadSecurity.sanitizeFileName("sub/dir/file.bin")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects empty or dot-dot filenames`() {
        DownloadSecurity.sanitizeFileName("../..")
    }

    @Test
    fun `computes deterministic sha256 hex`() {
        val file = tempFolder.newFile("sample.txt")
        file.writeText("hello")
        assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824", DownloadSecurity.sha256Hex(file))
    }
}
