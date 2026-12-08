package com.example.model

enum class ThemePreference(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark")
}

enum class ModelCapability(val shortLabel: String, val filterLabel: String) {
    TEXT("Text", "Text"),
    IMAGE_INPUT("Vision", "Image"),
    IMAGE_GENERATION("Image Gen", "Image"),
    AUDIO_INPUT("Audio In", "Audio"),
    AUDIO_GENERATION("Speech TTS", "Audio"),
    VIDEO_INPUT("Video In", "Video"),
    REASONING("Deep Think", "Text"),
    OFFLINE("Offline", "Offline")
}

enum class ModelTier(val badge: String) {
    FLAGSHIP("Flagship"),
    PRO("Pro"),
    FLASH("Flash"),
    FLASH_LITE("Flash-Lite"),
    IMAGE("Image"),
    AUDIO("Audio / TTS"),
    OFFLINE_ONNX("ONNX Local")
}

enum class ModelProvider {
    GEMINI_CLOUD,
    LOCAL_ONNX
}

enum class MediaKind {
    IMAGE,
    VIDEO,
    AUDIO
}

data class MediaAttachment(
    val uriString: String,
    val localPath: String,
    val mimeType: String,
    val displayName: String,
    val sizeBytes: Long,
    val kind: MediaKind
)

data class AiModelInfo(
    val id: String,
    val displayName: String,
    val description: String,
    val provider: ModelProvider,
    val tier: ModelTier,
    val capabilities: Set<ModelCapability>,
    val supportsThinkingLow: Boolean = false,
    val supportsThinkingMinimal: Boolean = false,
    val requiresBilling: Boolean = false,
    val isAvailable: Boolean = true,
    val sourceLabel: String = "Google Gemini",
    val lastVerifiedAt: Long = 0L
) {
    val isOffline: Boolean get() = provider == ModelProvider.LOCAL_ONNX
    val isImageGenerator: Boolean get() = ModelCapability.IMAGE_GENERATION in capabilities
    val isAudioGenerator: Boolean get() = ModelCapability.AUDIO_GENERATION in capabilities
    val supportsImageInput: Boolean get() = ModelCapability.IMAGE_INPUT in capabilities
    val supportsAudioInput: Boolean get() = ModelCapability.AUDIO_INPUT in capabilities
    val supportsVideoInput: Boolean get() = ModelCapability.VIDEO_INPUT in capabilities

    fun supportsAttachment(kind: MediaKind): Boolean = when (kind) {
        MediaKind.IMAGE -> supportsImageInput
        MediaKind.VIDEO -> supportsVideoInput
        MediaKind.AUDIO -> supportsAudioInput
    }
}

enum class MessageRole {
    USER,
    ASSISTANT
}

data class ChatMessage(
    val id: Long = 0L,
    val conversationId: Long,
    val role: MessageRole,
    val text: String,
    val modelId: String,
    val modelName: String,
    val timestamp: Long = System.currentTimeMillis(),
    val attachmentPath: String? = null,
    val attachmentMimeType: String? = null,
    val attachmentName: String? = null,
    val attachmentKind: MediaKind? = null,
    val generatedImagePath: String? = null,
    val generatedAudioPath: String? = null,
    val isError: Boolean = false,
    val latencyMs: Long = 0L,
    val estimatedTokens: Int = 0
)

data class ConversationSummary(
    val id: Long,
    val title: String,
    val updatedAt: Long,
    val lastModelId: String,
    val messageCount: Int
)

data class ModelUsageStat(
    val modelId: String,
    val modelName: String,
    val requestCount: Int,
    val successCount: Int,
    val errorCount: Int,
    val totalTokens: Long,
    val avgLatencyMs: Long
)

data class UsageOverview(
    val totalRequests: Int = 0,
    val successfulRequests: Int = 0,
    val failedRequests: Int = 0,
    val totalEstimatedTokens: Long = 0L,
    val avgLatencyMs: Long = 0L,
    val offlineRequests: Int = 0,
    val cloudRequests: Int = 0,
    val perModelStats: List<ModelUsageStat> = emptyList()
)

data class OnnxEngineStatus(
    val isCustomModelLoaded: Boolean = false,
    val modelDisplayName: String = "My AI Offline (Built-in Core)",
    val filePath: String? = null,
    val fileSizeBytes: Long = 0L,
    val inputNames: List<String> = emptyList(),
    val outputNames: List<String> = emptyList(),
    val runtimeVersion: String = "ONNX Runtime Mobile",
    val loadError: String? = null
)

data class UserPreferences(
    val themePreference: ThemePreference = ThemePreference.SYSTEM,
    val defaultModelId: String = DEFAULT_GEMINI_MODEL_ID,
    val offlineOnlyMode: Boolean = false,
    val customBackendUrl: String = "",
    val backendAuthHeaderName: String = "X-App-Client",
    val backendClientAlias: String = "",
    val customOnnxPath: String = "",
    val customOnnxName: String = "",
    val lastModelSyncAt: Long = 0L,
    val lastModelSyncSource: String = "Verified Gemini Catalog",
    val autoUpdateEnabled: Boolean = true,
    val githubReleasesRepo: String = "",
    val trustedSigningCertSha256: String = "",
    val remindLaterUntilMs: Long = 0L,
    val remindLaterVersionTag: String = "",
    val lastUpdateCheckAt: Long = 0L
)

const val DEFAULT_GEMINI_MODEL_ID = "gemini-4-hydrogen"
const val FALLBACK_GEMINI_MODEL_ID = "gemini-3.5-flash-lite"
const val OFFLINE_ONNX_MODEL_ID = "my-ai-offline-onnx"
const val MAX_INLINE_MEDIA_BYTES = 20L * 1024L * 1024L
