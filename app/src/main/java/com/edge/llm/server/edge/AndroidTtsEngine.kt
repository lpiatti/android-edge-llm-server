package com.edge.llm.server.edge

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.edge.llm.server.util.LogCategory
import com.edge.llm.server.util.ServerConsole
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import java.io.File
import java.util.Locale
import java.util.UUID

@Serializable
data class TtsVoiceInfo(
    val name: String,
    val locale: String,
    val quality: Int,
    val network_required: Boolean
)

/**
 * Pure-Kotlin validation & parameter normalization helpers for Android TTS (JVM-testable).
 */
object TtsRequestHelper {
    const val MAX_TEXT_CHARS = 4000

    private val openAiAliases = setOf("alloy", "echo", "fable", "onyx", "nova", "shimmer")

    fun normalizeSpeed(speed: Double?): Float =
        (speed ?: 1.0).toFloat().coerceIn(0.25f, 4.0f)

    fun normalizePitch(pitch: Double?): Float =
        (pitch ?: 1.0).toFloat().coerceIn(0.5f, 2.0f)

    fun resolveLocaleTag(language: String?, voice: String?): String {
        val langClean = language?.trim().orEmpty()
        if (langClean.isNotEmpty()) {
            return when (langClean.lowercase(Locale.US)) {
                "it" -> "it-IT"
                "en" -> "en-US"
                "es" -> "es-ES"
                "fr" -> "fr-FR"
                "de" -> "de-DE"
                else -> langClean.replace('_', '-')
            }
        }
        val voiceClean = voice?.trim().orEmpty()
        if (voiceClean.isNotEmpty() && voiceClean.lowercase(Locale.US) !in openAiAliases) {
            if (voiceClean.matches(Regex("^[A-Za-z]{2}([-_][A-Za-z]{2})?$"))) {
                return resolveLocaleTag(voiceClean, null)
            }
        }
        return "it-IT"
    }

    fun isValidWav(bytes: ByteArray): Boolean {
        if (bytes.size < 44) return false
        return bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'A'.code.toByte() &&
            bytes[10] == 'V'.code.toByte() &&
            bytes[11] == 'E'.code.toByte()
    }
}

/**
 * Native Android TextToSpeech synthesis engine (zero extra RAM/APK weight).
 * Generates standard WAV audio on-device for POST /v1/audio/speech.
 */
object AndroidTtsEngine {

    private val mutex = Mutex()

    @Volatile private var tts: TextToSpeech? = null

    private suspend fun ensureInitialized(context: Context): TextToSpeech {
        tts?.let { return it }
        return withContext(Dispatchers.Main) {
            tts?.let { return@withContext it }
            val ready = CompletableDeferred<Int>()
            var instance: TextToSpeech? = null
            instance = TextToSpeech(context.applicationContext) { status ->
                if (!ready.isCompleted) ready.complete(status)
            }
            val status = try {
                withTimeout(10_000L) { ready.await() }
            } catch (e: Exception) {
                try { instance.shutdown() } catch (_: Exception) {}
                throw IllegalStateException("Android TTS initialization timed out: ${e.message}")
            }
            if (status != TextToSpeech.SUCCESS) {
                try { instance.shutdown() } catch (_: Exception) {}
                throw IllegalStateException("Android TTS engine unavailable on this device (status=$status)")
            }
            tts = instance
            ServerConsole.log(LogCategory.ENGINE, "Android TTS initialized (${instance.voices?.size ?: 0} voices).")
            instance
        }
    }

    suspend fun listVoices(context: Context): List<TtsVoiceInfo> = mutex.withLock {
        val engine = ensureInitialized(context)
        withContext(Dispatchers.Default) {
            val rawVoices = try {
                engine.voices.orEmpty()
            } catch (_: Exception) {
                emptySet()
            }
            rawVoices
                .map { v ->
                    TtsVoiceInfo(
                        name = v.name,
                        locale = v.locale?.toLanguageTag() ?: "und",
                        quality = v.quality,
                        network_required = v.isNetworkConnectionRequired
                    )
                }
                .sortedWith(compareBy<TtsVoiceInfo> { it.network_required }.thenBy { it.locale }.thenBy { it.name })
        }
    }

    suspend fun synthesizeToWav(
        context: Context,
        text: String,
        voiceName: String? = null,
        language: String? = null,
        speed: Double? = null,
        pitch: Double? = null
    ): ByteArray {
        val cleanText = text.trim()
        require(cleanText.isNotEmpty()) { "'input' text must not be blank." }
        require(cleanText.length <= TtsRequestHelper.MAX_TEXT_CHARS) {
            "Input text exceeds max ${TtsRequestHelper.MAX_TEXT_CHARS} characters."
        }

        return mutex.withLock {
            val engine = ensureInitialized(context)
            val tmpDir = File(context.cacheDir, "tts_tmp").apply { mkdirs() }
            val outFile = File(tmpDir, "tts_${UUID.randomUUID()}.wav")

            try {
                val utteranceId = UUID.randomUUID().toString()
                val done = CompletableDeferred<Unit>()

                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) {
                        if (id == utteranceId && !done.isCompleted) done.complete(Unit)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) {
                        if (id == utteranceId && !done.isCompleted) {
                            done.completeExceptionally(IllegalStateException("TTS synthesis failed"))
                        }
                    }

                    override fun onError(id: String?, errorCode: Int) {
                        if (id == utteranceId && !done.isCompleted) {
                            done.completeExceptionally(IllegalStateException("TTS synthesis error code=$errorCode"))
                        }
                    }
                })

                val requestedVoice = voiceName?.trim().orEmpty()
                val matchedVoice = if (requestedVoice.isNotEmpty()) {
                    try {
                        engine.voices?.firstOrNull { it.name.equals(requestedVoice, ignoreCase = true) }
                    } catch (_: Exception) {
                        null
                    }
                } else {
                    null
                }

                if (matchedVoice != null) {
                    engine.voice = matchedVoice
                } else {
                    val tag = TtsRequestHelper.resolveLocaleTag(language, voiceName)
                    val locale = Locale.forLanguageTag(tag)
                    val langResult = engine.setLanguage(locale)
                    if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                        engine.setLanguage(Locale.US)
                    }
                }

                engine.setSpeechRate(TtsRequestHelper.normalizeSpeed(speed))
                engine.setPitch(TtsRequestHelper.normalizePitch(pitch))

                val res = engine.synthesizeToFile(cleanText, Bundle(), outFile, utteranceId)
                if (res != TextToSpeech.SUCCESS) {
                    throw IllegalStateException("TextToSpeech.synthesizeToFile failed immediately (code=$res)")
                }

                withTimeout(30_000L) { done.await() }

                if (!outFile.exists() || outFile.length() == 0L) {
                    throw IllegalStateException("TTS output file missing or empty")
                }
                val bytes = withContext(Dispatchers.IO) { outFile.readBytes() }
                if (!TtsRequestHelper.isValidWav(bytes)) {
                    throw IllegalStateException("TTS engine produced invalid WAV payload (${bytes.size} bytes)")
                }
                bytes
            } finally {
                try {
                    engine.setOnUtteranceProgressListener(null)
                } catch (_: Exception) {}
                outFile.delete()
            }
        }
    }

    fun shutdown() {
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        } finally {
            tts = null
        }
    }
}
