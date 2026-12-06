package com.edge.llm.server.edge

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.edge.llm.server.util.LogCategory
import com.edge.llm.server.util.ServerConsole
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import java.util.Base64
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@Serializable
data class OcrBox(val left: Int, val top: Int, val right: Int, val bottom: Int)

@Serializable
data class OcrBlock(
    val text: String,
    val lines: List<String>,
    val box: OcrBox? = null
)

@Serializable
data class OcrResponse(
    val text: String,
    val blocks: List<OcrBlock>,
    val elapsed_ms: Long,
    val width: Int,
    val height: Int,
    val engine: String = "mlkit-latin-ondevice"
)

/**
 * Pure-Kotlin input validation & base64 decoder for /v1/ocr (JVM-testable).
 */
object OcrInputParser {
    const val MAX_IMAGE_BYTES = 12 * 1024 * 1024

    fun decodeImageBase64(raw: String): ByteArray {
        var trimmed = raw.trim()
        require(trimmed.isNotEmpty()) { "'image_base64' must not be empty." }
        if (trimmed.startsWith("data:", ignoreCase = true)) {
            val comma = trimmed.indexOf(',')
            require(comma in 1 until trimmed.length - 1) { "Invalid data URL image payload." }
            trimmed = trimmed.substring(comma + 1)
        }
        val compact = trimmed.replace(Regex("\\s+"), "")
        val decoded = try {
            Base64.getDecoder().decode(compact)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("Invalid base64 image encoding: ${e.message}")
        }
        require(decoded.isNotEmpty()) { "Decoded image payload is empty." }
        require(decoded.size <= MAX_IMAGE_BYTES) {
            "Image exceeds max allowed size (${MAX_IMAGE_BYTES / (1024 * 1024)} MB)."
        }
        return decoded
    }
}

/**
 * On-device ML Kit Latin OCR engine with memory-safe image downsampling (2560px max side).
 */
object OcrEngine {

    private const val MAX_DIMENSION_PX = 2560

    private val mutex = Mutex()

    @Volatile private var recognizer: TextRecognizer? = null

    private fun getRecognizer(): TextRecognizer {
        return recognizer ?: TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).also {
            recognizer = it
            ServerConsole.log(LogCategory.ENGINE, "ML Kit Latin OCR initialized.")
        }
    }

    suspend fun recognize(imageBytes: ByteArray): OcrResponse {
        require(imageBytes.isNotEmpty()) { "Image payload must not be empty." }
        require(imageBytes.size <= OcrInputParser.MAX_IMAGE_BYTES) {
            "Image exceeds max allowed size (${OcrInputParser.MAX_IMAGE_BYTES / (1024 * 1024)} MB)."
        }

        return mutex.withLock {
            val started = System.currentTimeMillis()
            val bitmap = withContext(Dispatchers.Default) { decodeBoundedBitmap(imageBytes) }
            try {
                val inputImage = InputImage.fromBitmap(bitmap, 0)
                val client = getRecognizer()
                val visionText = withTimeout(30_000L) {
                    suspendCancellableCoroutine { cont ->
                        client.process(inputImage)
                            .addOnSuccessListener { result ->
                                if (cont.isActive) cont.resume(result)
                            }
                            .addOnFailureListener { err ->
                                if (cont.isActive) cont.resumeWithException(err)
                            }
                    }
                }
                val blocks = visionText.textBlocks.map { block ->
                    val rect = block.boundingBox
                    OcrBlock(
                        text = block.text,
                        lines = block.lines.map { it.text },
                        box = rect?.let { OcrBox(it.left, it.top, it.right, it.bottom) }
                    )
                }
                val elapsed = System.currentTimeMillis() - started
                OcrResponse(
                    text = visionText.text,
                    blocks = blocks,
                    elapsed_ms = elapsed,
                    width = bitmap.width,
                    height = bitmap.height
                )
            } finally {
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
        }
    }

    private fun decodeBoundedBitmap(bytes: ByteArray): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalArgumentException("Unsupported or corrupted image bytes.")
        }
        var sampleSize = 1
        var w = bounds.outWidth
        var h = bounds.outHeight
        while (maxOf(w, h) > MAX_DIMENSION_PX) {
            sampleSize *= 2
            w /= 2
            h /= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            ?: throw IllegalArgumentException("Failed to decode image into bitmap.")
    }

    fun close() {
        try {
            recognizer?.close()
        } catch (_: Exception) {
        } finally {
            recognizer = null
        }
    }
}
