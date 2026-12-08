package com.example.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.util.Log
import com.example.model.ChatMessage
import com.example.model.MessageRole
import com.example.model.OFFLINE_ONNX_MODEL_ID
import com.example.model.OnnxEngineStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

private const val TAG = "OnnxOfflineEngine"
private const val BUNDLED_ASSET_NAME = "my_ai_model.onnx"

/**
 * Local ONNX Runtime engine backing the "My AI Offline" model.
 * - Automatically detects and loads either a user-imported `.onnx` file or a bundled
 *   `assets/my_ai_model.onnx` model into Microsoft ONNX Runtime (`OrtSession`).
 * - Continues working 100% without internet via a deterministic on-device local core
 *   when no external `.onnx` weights file has been imported yet.
 */
class OnnxOfflineEngine(private val context: Context) {

    private var ortEnvironment: OrtEnvironment? = null
    private var ortSession: OrtSession? = null

    private val _status = MutableStateFlow(OnnxEngineStatus())
    val status: StateFlow<OnnxEngineStatus> = _status.asStateFlow()

    suspend fun initialize(customModelPath: String?, customModelName: String?) =
        withContext(Dispatchers.IO) {
            closeSession()
            val candidateFile = resolveModelFile(customModelPath)
            if (candidateFile == null) {
                _status.value = OnnxEngineStatus(
                    isCustomModelLoaded = false,
                    modelDisplayName = "My AI Offline (Built-in Core)",
                    runtimeVersion = "ONNX Runtime 1.20 • Ready for .onnx import"
                )
                return@withContext
            }

            try {
                val env = ortEnvironment ?: OrtEnvironment.getEnvironment().also { ortEnvironment = it }
                val options = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(2)
                }
                val session = env.createSession(candidateFile.absolutePath, options)
                ortSession = session

                val inputs = session.inputNames.toList()
                val outputs = session.outputNames.toList()
                val name = customModelName?.takeIf { it.isNotBlank() } ?: candidateFile.name

                _status.value = OnnxEngineStatus(
                    isCustomModelLoaded = true,
                    modelDisplayName = name,
                    filePath = candidateFile.absolutePath,
                    fileSizeBytes = candidateFile.length(),
                    inputNames = inputs,
                    outputNames = outputs,
                    runtimeVersion = "ONNX Runtime 1.20 Active",
                    loadError = null
                )
                Log.d(TAG, "Loaded ONNX model '$name' (inputs=$inputs, outputs=$outputs)")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load ONNX model", e)
                _status.value = OnnxEngineStatus(
                    isCustomModelLoaded = false,
                    modelDisplayName = "My AI Offline (Fallback Core)",
                    filePath = candidateFile.absolutePath,
                    loadError = e.localizedMessage ?: "Failed to load ONNX model file."
                )
            }
        }

    suspend fun generateOfflineResponse(
        prompt: String,
        history: List<ChatMessage>,
        onStreamChunk: (String) -> Unit
    ): AiGenerationResult = withContext(Dispatchers.Default) {
        val startMs = System.currentTimeMillis()
        val session = ortSession
        val env = ortEnvironment

        val responseText = if (session != null && env != null) {
            runCustomOnnxSession(env, session, prompt, history)
        } else {
            runBuiltInOfflineCore(prompt, history)
        }

        // Smooth local streaming feedback
        val words = responseText.split(" ")
        val builder = StringBuilder()
        val chunkSize = (words.size / 14).coerceAtLeast(2)
        for (index in words.indices step chunkSize) {
            val end = (index + chunkSize).coerceAtMost(words.size)
            if (builder.isNotEmpty()) builder.append(' ')
            builder.append(words.subList(index, end).joinToString(" "))
            onStreamChunk(builder.toString())
            delay(18L)
        }

        val latency = System.currentTimeMillis() - startMs
        val currentStatus = _status.value
        val displayLabel = if (currentStatus.isCustomModelLoaded) {
            "My AI Offline (${currentStatus.modelDisplayName})"
        } else {
            "My AI Offline"
        }

        AiGenerationResult(
            text = responseText,
            effectiveModelId = OFFLINE_ONNX_MODEL_ID,
            effectiveModelName = displayLabel,
            latencyMs = latency,
            inputTokensEstimate = (prompt.length / 4).coerceAtLeast(1),
            outputTokensEstimate = (responseText.length / 4).coerceAtLeast(1)
        )
    }

    private fun runCustomOnnxSession(
        env: OrtEnvironment,
        session: OrtSession,
        prompt: String,
        history: List<ChatMessage>
    ): String {
        val tensorsToClose = mutableListOf<OnnxTensor>()
        return try {
            val tokens = tokenizePrompt(prompt, maxLength = 32)
            val inputMap = LinkedHashMap<String, OnnxTensor>()

            for ((inputName, nodeInfo) in session.inputInfo) {
                val tensorInfo = nodeInfo.info as? TensorInfo ?: continue
                val shape = resolveConcreteShape(tensorInfo.shape, tokens.size)
                val elementCount = shape.fold(1L) { acc, d -> acc * d }.toInt().coerceAtLeast(1)

                val tensor = when (tensorInfo.type) {
                    ai.onnxruntime.OnnxJavaType.INT64 -> {
                        val data = LongArray(elementCount) { i ->
                            when {
                                inputName.contains("mask", ignoreCase = true) ->
                                    if (i < tokens.size && tokens[i] != 0L) 1L else 0L
                                inputName.contains("type", ignoreCase = true) -> 0L
                                else -> tokens.getOrElse(i) { 0L }
                            }
                        }
                        OnnxTensor.createTensor(env, LongBuffer.wrap(data), shape)
                    }
                    ai.onnxruntime.OnnxJavaType.FLOAT -> {
                        val data = FloatArray(elementCount) { i ->
                            (tokens.getOrElse(i) { 0L } % 1000L) / 1000f
                        }
                        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)
                    }
                    else -> {
                        val data = LongArray(elementCount) { i -> tokens.getOrElse(i) { 0L } }
                        OnnxTensor.createTensor(env, LongBuffer.wrap(data), shape)
                    }
                }
                tensorsToClose += tensor
                inputMap[inputName] = tensor
            }

            session.run(inputMap).use { results ->
                val summaryLines = mutableListOf<String>()
                for ((outName, onnxValue) in results) {
                    val raw = onnxValue.value
                    summaryLines += formatOnnxOutput(outName, raw)
                }
                val modelName = _status.value.modelDisplayName
                buildString {
                    append("Executed on-device ONNX model **$modelName** (offline).\n\n")
                    append(summaryLines.joinToString("\n"))
                    append("\n\n")
                    append(runBuiltInOfflineCore(prompt, history, includeFooter = false))
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "ONNX tensor invocation schema mismatch; returning diagnostic + offline core", e)
            "Your ONNX model (${_status.value.modelDisplayName}) is loaded in ONNX Runtime, " +
                "but its input signature (${session.inputNames.joinToString()}) requires custom tensor preprocessing " +
                "(${e.localizedMessage ?: "shape mismatch"}).\n\n" +
                runBuiltInOfflineCore(prompt, history, includeFooter = false)
        } finally {
            tensorsToClose.forEach { runCatching { it.close() } }
        }
    }

    private fun runBuiltInOfflineCore(
        prompt: String,
        history: List<ChatMessage>,
        includeFooter: Boolean = true
    ): String {
        val trimmed = prompt.trim()
        val lower = trimmed.lowercase(Locale.US)

        // 1. Offline math evaluator
        val mathResult = tryEvaluateSimpleMath(trimmed)
        if (mathResult != null) {
            return buildOfflineAnswer(
                body = "Calculated offline:\n`$trimmed` = **$mathResult**",
                includeFooter = includeFooter
            )
        }

        // 2. Date / time queries
        if (lower.contains("what time") || lower.contains("current time") || lower.contains("today's date") || lower == "date") {
            val formatted = SimpleDateFormat("EEEE, MMM d, yyyy 'at' h:mm a", Locale.getDefault()).format(Date())
            return buildOfflineAnswer(
                body = "Local device time: **$formatted**.",
                includeFooter = includeFooter
            )
        }

        // 3. Conversation history recall (demonstrating preserved context across model switches!)
        if (lower.contains("summary") || lower.contains("recap") || lower.contains("what did we talk") || lower.contains("history")) {
            val recent = history.filter { !it.isError && it.text.isNotBlank() }.takeLast(6)
            if (recent.isNotEmpty()) {
                val bullets = recent.joinToString("\n") { msg ->
                    val who = if (msg.role == MessageRole.USER) "You" else msg.modelName
                    val snippet = msg.text.replace("\n", " ").take(95)
                    "- **$who**: $snippet${if (msg.text.length > 95) "…" else ""}"
                }
                return buildOfflineAnswer(
                    body = "Here is a local recap of our current conversation (${history.size} messages preserved across model switches):\n\n$bullets",
                    includeFooter = includeFooter
                )
            }
        }

        // 4. Text analysis utility (word count / char count)
        if (lower.startsWith("count ") || lower.contains("word count")) {
            val words = trimmed.split(Regex("\\s+")).filter { it.isNotBlank() }
            return buildOfflineAnswer(
                body = "Offline text metrics:\n- Words: **${words.size}**\n- Characters: **${trimmed.length}**",
                includeFooter = includeFooter
            )
        }

        // 5. Greetings / identity / ONNX info
        if (lower in setOf("hi", "hello", "hey", "yo") || lower.contains("who are you") || lower.contains("onnx")) {
            return buildOfflineAnswer(
                body = "Hello! I'm **My AI Offline**, running completely on-device with zero internet required.\n\n" +
                    "What I can do offline:\n" +
                    "- Run your custom independently trained `.onnx` model via ONNX Runtime\n" +
                    "- Keep your conversation context when you switch between Gemini Cloud models and Offline mode\n" +
                    "- Answer quick local math, time, text stats, and conversation recaps",
                includeFooter = includeFooter
            )
        }

        // 6. Context-aware offline response
        val lastTopic = history.lastOrNull { it.role == MessageRole.USER && it.text != prompt }?.text?.take(60)
        val contextNote = if (!lastTopic.isNullOrBlank()) {
            "\n\nContext kept from earlier in this thread (\"$lastTopic…\")."
        } else {
            ""
        }

        return buildOfflineAnswer(
            body = "Received locally in offline mode: \"$trimmed\".$contextNote\n\n" +
                "To run your custom neural text/classification weights here, import your `.onnx` file in **Settings → My AI Offline (ONNX Model)**, or switch to a **Google Gemini** model in the top selector whenever you're online.",
            includeFooter = includeFooter
        )
    }

    private fun buildOfflineAnswer(body: String, includeFooter: Boolean): String {
        if (!includeFooter) return body
        return "$body\n\n_Processed locally • Zero internet used_"
    }

    private fun tokenizePrompt(text: String, maxLength: Int): LongArray {
        val tokens = text.lowercase(Locale.US)
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
            .take(maxLength)
            .map { word -> (abs(word.hashCode()) % 30000 + 1).toLong() }
        val padded = LongArray(maxLength) { 0L }
        tokens.forEachIndexed { idx, id -> padded[idx] = id }
        return padded
    }

    private fun resolveConcreteShape(rawShape: LongArray, defaultSeqLen: Int): LongArray {
        if (rawShape.isEmpty()) return longArrayOf(1L, defaultSeqLen.toLong())
        return LongArray(rawShape.size) { index ->
            val dim = rawShape[index]
            when {
                dim > 0L -> dim
                index == 0 -> 1L
                else -> defaultSeqLen.toLong()
            }
        }
    }

    private fun formatOnnxOutput(name: String, raw: Any?): String {
        return when (raw) {
            is FloatArray -> "- Output `$name`: top values [${raw.take(5).joinToString { "%.3f".format(it) }}]"
            is LongArray -> "- Output `$name`: tokens [${raw.take(8).joinToString()}]"
            is Array<*> -> "- Output `$name`: tensor rank ${raw.size} (evaluated successfully)"
            else -> "- Output `$name`: $raw"
        }
    }

    private fun tryEvaluateSimpleMath(input: String): String? {
        val cleaned = input
            .removePrefix("calculate ")
            .removePrefix("calc ")
            .removePrefix("what is ")
            .removeSuffix("?")
            .trim()
        val match = Regex("""^(-?\d+(?:\.\d+)?)\s*([+\-*/^])\s*(-?\d+(?:\.\d+)?)$""").matchEntire(cleaned)
            ?: return null
        val a = match.groupValues[1].toDoubleOrNull() ?: return null
        val op = match.groupValues[2]
        val b = match.groupValues[3].toDoubleOrNull() ?: return null
        val result = when (op) {
            "+" -> a + b
            "-" -> a - b
            "*" -> a * b
            "/" -> if (b == 0.0) return "Undefined (division by zero)" else a / b
            "^" -> a.pow(b)
            else -> return null
        }
        return if (result % 1.0 == 0.0 && abs(result) < 1e12) {
            result.toLong().toString()
        } else {
            String.format(Locale.US, "%.4f", result).trimEnd('0').trimEnd('.')
        }
    }

    private fun resolveModelFile(customModelPath: String?): File? {
        if (!customModelPath.isNullOrBlank()) {
            val file = File(customModelPath)
            if (file.exists() && file.length() > 0L) return file
        }
        // Check bundled assets/my_ai_model.onnx if developer placed weights in assets
        val hasAsset = runCatching {
            context.assets.list("")?.contains(BUNDLED_ASSET_NAME) == true
        }.getOrDefault(false)
        if (!hasAsset) return null

        val cached = File(context.filesDir, "onnx/$BUNDLED_ASSET_NAME")
        if (!cached.exists()) {
            cached.parentFile?.mkdirs()
            context.assets.open(BUNDLED_ASSET_NAME).use { input ->
                cached.outputStream().use { output -> input.copyTo(output) }
            }
        }
        return cached
    }

    fun closeSession() {
        runCatching { ortSession?.close() }
        ortSession = null
    }
}
