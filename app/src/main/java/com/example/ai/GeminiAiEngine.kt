package com.example.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.example.model.AiModelInfo
import com.example.model.ChatMessage
import com.example.model.FALLBACK_GEMINI_MODEL_ID
import com.example.model.MAX_INLINE_MEDIA_BYTES
import com.example.model.MediaAttachment
import com.example.model.MediaKind
import com.example.model.MessageRole
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.ImagePart
import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

private const val TAG = "GeminiAiEngine"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L
private const val IMAGE_GEN_TIMEOUT_MS = 60_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded"
)

data class AiGenerationResult(
    val text: String,
    val effectiveModelId: String,
    val effectiveModelName: String,
    val usedFallback: Boolean = false,
    val generatedImagePath: String? = null,
    val generatedAudioPath: String? = null,
    val latencyMs: Long = 0L,
    val inputTokensEstimate: Int = 0,
    val outputTokensEstimate: Int = 0
)

class GeminiAiEngine(private val context: Context) {

    private val fallbackTextModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FALLBACK_GEMINI_MODEL_ID,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            },
            systemInstruction = defaultSystemInstruction()
        )
    }

    private fun defaultSystemInstruction(): Content = content {
        text(
            "You are My AI, a helpful, concise, accurate multimodal assistant running on Android. " +
                "Respond clearly using clean formatting when helpful."
        )
    }

    private fun buildTextOrMultimodalModel(modelInfo: AiModelInfo): GenerativeModel {
        val config = generationConfig {
            when {
                modelInfo.id == "gemini-3.5-flash-lite" -> {
                    thinkingConfig = thinkingConfig {
                        thinkingLevel = ThinkingLevel.MINIMAL
                    }
                }
                modelInfo.supportsThinkingLow -> {
                    // gemini-4-hydrogen, gemini-3.8-flash, gemini-4-argon reject MINIMAL (HTTP 400).
                    thinkingConfig = thinkingConfig {
                        thinkingLevel = ThinkingLevel.LOW
                    }
                }
            }
        }
        return Firebase.ai.generativeModel(
            modelName = modelInfo.id,
            generationConfig = config,
            systemInstruction = defaultSystemInstruction()
        )
    }

    private fun buildImageGenerationModel(modelInfo: AiModelInfo): GenerativeModel {
        val config = generationConfig {
            responseModalities = listOf(ResponseModality.IMAGE, ResponseModality.TEXT)
        }
        return Firebase.ai.generativeModel(
            modelName = modelInfo.id,
            generationConfig = config
        )
    }

    private fun buildAudioTtsModel(modelInfo: AiModelInfo): GenerativeModel {
        val config = generationConfig {
            responseModalities = listOf(ResponseModality.AUDIO)
        }
        return Firebase.ai.generativeModel(
            modelName = modelInfo.id,
            generationConfig = config
        )
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    suspend fun generateChatResponse(
        modelInfo: AiModelInfo,
        history: List<ChatMessage>,
        prompt: String,
        attachment: MediaAttachment?,
        onStreamChunk: (String) -> Unit
    ): AiGenerationResult {
        val startMs = System.currentTimeMillis()
        val inputTokenEstimate = estimateTokens(prompt) + history.takeLast(12).sumOf { estimateTokens(it.text) }

        return when {
            modelInfo.isImageGenerator -> generateImageResponse(
                modelInfo = modelInfo,
                prompt = prompt,
                attachment = attachment,
                startMs = startMs,
                inputTokens = inputTokenEstimate
            )
            modelInfo.isAudioGenerator -> generateAudioTtsResponse(
                modelInfo = modelInfo,
                prompt = prompt,
                startMs = startMs,
                inputTokens = inputTokenEstimate
            )
            else -> generateStreamingChatResponse(
                modelInfo = modelInfo,
                history = history,
                prompt = prompt,
                attachment = attachment,
                startMs = startMs,
                inputTokens = inputTokenEstimate,
                onStreamChunk = onStreamChunk
            )
        }
    }

    private suspend fun generateStreamingChatResponse(
        modelInfo: AiModelInfo,
        history: List<ChatMessage>,
        prompt: String,
        attachment: MediaAttachment?,
        startMs: Long,
        inputTokens: Int,
        onStreamChunk: (String) -> Unit
    ): AiGenerationResult {
        val primaryModel = buildTextOrMultimodalModel(modelInfo)
        val chatHistory = buildGeminiHistory(history)
        val userContent = buildUserContent(prompt, attachment)

        var usedFallback = false
        val replyText = try {
            withTimeout(PRIMARY_TIMEOUT_MS) {
                streamChat(primaryModel, chatHistory, userContent, onStreamChunk)
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            if (modelInfo.id == FALLBACK_GEMINI_MODEL_ID) throw e
            Log.w(TAG, "${modelInfo.id} timed out after ${PRIMARY_TIMEOUT_MS}ms; failing over to $FALLBACK_GEMINI_MODEL_ID", e)
            usedFallback = true
            onStreamChunk("")
            withTimeout(FALLBACK_TIMEOUT_MS) {
                streamChat(fallbackTextModel, chatHistory, userContent, onStreamChunk)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e) || modelInfo.id == FALLBACK_GEMINI_MODEL_ID) {
                throw e
            }
            Log.w(TAG, "${modelInfo.id} hit transient error; failing over to $FALLBACK_GEMINI_MODEL_ID", e)
            usedFallback = true
            onStreamChunk("")
            withTimeout(FALLBACK_TIMEOUT_MS) {
                streamChat(fallbackTextModel, chatHistory, userContent, onStreamChunk)
            }
        }

        val finalText = replyText.trim()
        if (finalText.isEmpty()) {
            throw IllegalStateException("Model returned an empty response.")
        }

        val latency = System.currentTimeMillis() - startMs
        return AiGenerationResult(
            text = finalText,
            effectiveModelId = if (usedFallback) FALLBACK_GEMINI_MODEL_ID else modelInfo.id,
            effectiveModelName = if (usedFallback) "Gemini 3.5 Flash-Lite (Failover)" else modelInfo.displayName,
            usedFallback = usedFallback,
            latencyMs = latency,
            inputTokensEstimate = inputTokens,
            outputTokensEstimate = estimateTokens(finalText)
        )
    }

    private suspend fun streamChat(
        model: GenerativeModel,
        history: List<Content>,
        userContent: Content,
        onStreamChunk: (String) -> Unit
    ): String {
        val chat = model.startChat(history = history)
        val accumulated = StringBuilder()
        chat.sendMessageStream(userContent).collect { chunk ->
            val delta = chunk.text
            if (!delta.isNullOrEmpty()) {
                accumulated.append(delta)
                onStreamChunk(accumulated.toString())
            }
        }
        return accumulated.toString()
    }

    private suspend fun generateImageResponse(
        modelInfo: AiModelInfo,
        prompt: String,
        attachment: MediaAttachment?,
        startMs: Long,
        inputTokens: Int
    ): AiGenerationResult {
        val imageModel = buildImageGenerationModel(modelInfo)
        val requestContent = buildUserContent(prompt, attachment)

        val response = withTimeout(IMAGE_GEN_TIMEOUT_MS) {
            imageModel.generateContent(requestContent)
        }

        val parts = response.candidates.firstOrNull()?.content?.parts.orEmpty()
        val bitmap = parts.filterIsInstance<ImagePart>().firstOrNull()?.image
            ?: throw IllegalStateException(
                "No image was returned by ${modelInfo.displayName}. Note that Gemini image models require Firebase Blaze billing."
            )

        val savedPath = saveGeneratedBitmap(bitmap)
        val caption = response.text?.takeIf { it.isNotBlank() }
            ?: "Generated image with ${modelInfo.displayName}."
        val latency = System.currentTimeMillis() - startMs

        return AiGenerationResult(
            text = caption,
            effectiveModelId = modelInfo.id,
            effectiveModelName = modelInfo.displayName,
            generatedImagePath = savedPath,
            latencyMs = latency,
            inputTokensEstimate = inputTokens,
            outputTokensEstimate = 256 + estimateTokens(caption)
        )
    }

    private suspend fun generateAudioTtsResponse(
        modelInfo: AiModelInfo,
        prompt: String,
        startMs: Long,
        inputTokens: Int
    ): AiGenerationResult {
        val ttsModel = buildAudioTtsModel(modelInfo)
        val response = withTimeout(FALLBACK_TIMEOUT_MS) {
            ttsModel.generateContent(prompt)
        }

        val parts = response.candidates.firstOrNull()?.content?.parts.orEmpty()
        val audioPart = parts.filterIsInstance<InlineDataPart>()
            .firstOrNull { it.mimeType.startsWith("audio/", ignoreCase = true) }

        val savedAudioPath = if (audioPart != null) {
            saveGeneratedAudio(audioPart.inlineData, audioPart.mimeType)
        } else {
            null
        }

        val responseText = response.text?.takeIf { it.isNotBlank() }
            ?: if (savedAudioPath != null) {
                "Synthesized audio clip with ${modelInfo.displayName}. Tap Play below to listen."
            } else {
                throw IllegalStateException("No audio output was returned by ${modelInfo.displayName}.")
            }

        val latency = System.currentTimeMillis() - startMs
        return AiGenerationResult(
            text = responseText,
            effectiveModelId = modelInfo.id,
            effectiveModelName = modelInfo.displayName,
            generatedAudioPath = savedAudioPath,
            latencyMs = latency,
            inputTokensEstimate = inputTokens,
            outputTokensEstimate = estimateTokens(responseText) + 128
        )
    }

    private suspend fun buildUserContent(prompt: String, attachment: MediaAttachment?): Content =
        withContext(Dispatchers.IO) {
            content("user") {
                if (attachment != null) {
                    val file = File(attachment.localPath)
                    if (!file.exists()) {
                        throw IllegalArgumentException("Attached file could not be read.")
                    }
                    if (file.length() > MAX_INLINE_MEDIA_BYTES) {
                        throw IllegalArgumentException("Attachment exceeds 20 MB inline limit.")
                    }
                    when (attachment.kind) {
                        MediaKind.IMAGE -> {
                            val bitmap = decodeScaledBitmap(file)
                                ?: throw IllegalArgumentException("Unable to decode image attachment.")
                            image(bitmap)
                        }
                        MediaKind.VIDEO, MediaKind.AUDIO -> {
                            val bytes = file.readBytes()
                            inlineData(bytes, attachment.mimeType)
                        }
                    }
                }
                val effectivePrompt = prompt.ifBlank {
                    when (attachment?.kind) {
                        MediaKind.IMAGE -> "Describe and analyze this image."
                        MediaKind.VIDEO -> "Summarize and analyze this video."
                        MediaKind.AUDIO -> "Transcribe and analyze this audio clip."
                        null -> ""
                    }
                }
                if (effectivePrompt.isNotBlank()) {
                    text(effectivePrompt)
                }
            }
        }

    private fun buildGeminiHistory(messages: List<ChatMessage>): List<Content> {
        val validMessages = messages.filter { !it.isError && it.text.isNotBlank() }.takeLast(20)
        val result = mutableListOf<Content>()
        for (msg in validMessages) {
            val role = if (msg.role == MessageRole.USER) "user" else "model"
            // Gemini multi-turn history must alternate roles cleanly
            if (result.isEmpty() && role != "user") continue
            if (result.isNotEmpty() && result.last().role == role) continue
            result += content(role) { text(msg.text) }
        }
        // Ensure history ends on model turn before next user message
        if (result.isNotEmpty() && result.last().role == "user") {
            result.removeAt(result.lastIndex)
        }
        return result
    }

    private fun decodeScaledBitmap(file: File, maxDimension: Int = 1536): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sampleSize = 1
        while (bounds.outWidth / sampleSize > maxDimension || bounds.outHeight / sampleSize > maxDimension) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }

    private suspend fun saveGeneratedBitmap(bitmap: Bitmap): String = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, "generated_images").apply { mkdirs() }
        val file = File(dir, "img_${UUID.randomUUID()}.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
        }
        file.absolutePath
    }

    private suspend fun saveGeneratedAudio(bytes: ByteArray, mimeType: String): String =
        withContext(Dispatchers.IO) {
            val dir = File(context.filesDir, "generated_audio").apply { mkdirs() }
            val isRawPcm = mimeType.contains("L16", ignoreCase = true) ||
                mimeType.contains("pcm", ignoreCase = true)
            val ext = when {
                isRawPcm -> "wav"
                mimeType.contains("mp3") || mimeType.contains("mpeg") -> "mp3"
                mimeType.contains("ogg") -> "ogg"
                else -> "wav"
            }
            val file = File(dir, "tts_${UUID.randomUUID()}.$ext")
            val payload = if (isRawPcm) wrapPcmAsWav(bytes, sampleRate = 24000, channels = 1, bitsPerSample = 16) else bytes
            file.writeBytes(payload)
            file.absolutePath
        }

    private fun wrapPcmAsWav(
        pcmData: ByteArray,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int
    ): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val dataSize = pcmData.size
        val chunkSize = 36 + dataSize
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(chunkSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1.toShort())
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort((channels * bitsPerSample / 8).toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()
        return header + pcmData
    }

    private fun estimateTokens(text: String): Int = (text.length / 4).coerceAtLeast(if (text.isBlank()) 0 else 1)
}
