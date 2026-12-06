package com.edge.llm.server.edge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipInstallerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createZip(entries: Map<String, String>): File {
        val zipFile = tempFolder.newFile("bundle_${System.nanoTime()}.zip")
        ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
            entries.forEach { (name, content) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return zipFile
    }

    @Test
    fun `extracts valid zip and replaces destination atomically`() {
        val destDir = File(tempFolder.root, "webui")
        destDir.mkdirs()
        File(destDir, "stale.txt").writeText("old")

        val zipFile = createZip(
            mapOf(
                "index.html" to "<html>ok</html>",
                "app.js" to "console.log('v2.2');",
                "manifest.json" to """{"version":"2.2.0","min_app_version":"2.2.0","notes":"ci"}"""
            )
        )
        val expectedSha = DownloadSecurity.sha256Hex(zipFile)

        val manifest = ZipInstaller.extractSafe(zipFile, destDir, expectedSha)
        assertNotNull(manifest)
        assertEquals("2.2.0", manifest?.version)
        assertTrue(File(destDir, "index.html").exists())
        assertTrue(File(destDir, "app.js").exists())
        assertFalse(File(destDir, "stale.txt").exists())
    }

    @Test
    fun `flattens single wrapper directory`() {
        val destDir = File(tempFolder.root, "webui_flat")
        val zipFile = createZip(
            mapOf(
                "webui/index.html" to "<html>flat</html>",
                "webui/style.css" to "body {}"
            )
        )

        ZipInstaller.extractSafe(zipFile, destDir, null)
        assertTrue(File(destDir, "index.html").exists())
        assertTrue(File(destDir, "style.css").exists())
    }

    @Test(expected = SecurityException::class)
    fun `rejects zip slip traversal`() {
        val destDir = File(tempFolder.root, "webui_slip")
        val zipFile = createZip(
            mapOf(
                "index.html" to "<html>ok</html>",
                "../../evil.txt" to "pwned"
            )
        )
        ZipInstaller.extractSafe(zipFile, destDir, null)
    }

    @Test(expected = IllegalStateException::class)
    fun `rejects sha256 mismatch`() {
        val destDir = File(tempFolder.root, "webui_sha")
        val zipFile = createZip(mapOf("index.html" to "<html>ok</html>"))
        ZipInstaller.extractSafe(zipFile, destDir, "0000000000000000000000000000000000000000000000000000000000000000")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects bundle without index html`() {
        val destDir = File(tempFolder.root, "webui_no_index")
        val zipFile = createZip(mapOf("app.js" to "console.log(1);"))
        ZipInstaller.extractSafe(zipFile, destDir, null)
    }
}
