package com.example.data.discovery

import com.example.model.AiModelInfo
import com.example.model.ModelCapability
import com.example.model.ModelProvider
import com.example.model.ModelTier
import com.example.model.OFFLINE_ONNX_MODEL_ID

/**
 * Automatically filters out deprecated/unavailable Gemini model IDs and infers
 * Text, Vision, Image Generation, Audio, Video, and Reasoning capabilities
 * from official model metadata and naming conventions.
 */
object ModelCapabilityClassifier {

    private val DEPRECATED_PREFIXES = listOf(
        "gemini-1.0",
        "gemini-1.5",
        "gemini-2.0",
        "gemini-2.5",
        "gemini-pro",
        "gemini-ultra",
        "gemini-3.1-flash-image",
        "text-bison",
        "chat-bison",
        "embedding-",
        "text-embedding-",
        "aqa"
    )

    fun isDeprecatedOrUnsupported(rawModelId: String): Boolean {
        val id = normalizeModelId(rawModelId)
        if (id == OFFLINE_ONNX_MODEL_ID) return false
        if (!id.startsWith("gemini-")) return true
        if (id.contains("embedding") || id.contains("live-only") || id.contains("veo")) return true
        return DEPRECATED_PREFIXES.any { prefix ->
            id == prefix || id.startsWith("$prefix-") || id.startsWith("${prefix}_")
        }
    }

    fun normalizeModelId(rawId: String): String {
        return rawId.trim()
            .removePrefix("models/")
            .removePrefix("publishers/google/models/")
            .lowercase()
    }

    fun classifyModel(
        rawId: String,
        displayName: String? = null,
        description: String? = null,
        supportedMethods: List<String> = emptyList(),
        sourceLabel: String = "Google Gemini API"
    ): AiModelInfo? {
        val id = normalizeModelId(rawId)
        if (isDeprecatedOrUnsupported(id)) return null

        // If API provides supportedGenerationMethods, ensure generateContent is supported
        if (supportedMethods.isNotEmpty() &&
            supportedMethods.none { it.equals("generateContent", ignoreCase = true) }
        ) {
            return null
        }

        // Match against verified latest Gemini family metadata first
        val curated = verifiedCuratedCatalog().firstOrNull { it.id == id }
        if (curated != null) {
            return curated.copy(
                displayName = displayName?.takeIf { it.isNotBlank() } ?: curated.displayName,
                description = description?.takeIf { it.isNotBlank() } ?: curated.description,
                sourceLabel = sourceLabel,
                lastVerifiedAt = System.currentTimeMillis()
            )
        }

        val lowerName = (displayName ?: id).lowercase()
        val lowerDesc = description.orEmpty().lowercase()
        val capabilities = mutableSetOf<ModelCapability>()

        val isImageGen = id.contains("image") || id.contains("nano-banana") ||
            lowerDesc.contains("generate image") || lowerDesc.contains("image generation")
        val isTts = id.contains("tts") || lowerDesc.contains("text-to-speech") ||
            lowerDesc.contains("speech generation")

        when {
            isImageGen -> {
                capabilities += ModelCapability.TEXT
                capabilities += ModelCapability.IMAGE_INPUT
                capabilities += ModelCapability.IMAGE_GENERATION
                if (!id.contains("pro-image")) {
                    capabilities += ModelCapability.VIDEO_INPUT
                }
            }
            isTts -> {
                capabilities += ModelCapability.TEXT
                capabilities += ModelCapability.AUDIO_GENERATION
            }
            else -> {
                capabilities += ModelCapability.TEXT
                capabilities += ModelCapability.IMAGE_INPUT
                capabilities += ModelCapability.AUDIO_INPUT
                capabilities += ModelCapability.VIDEO_INPUT
                if (id.contains("pro") || id.contains("argon") || id.contains("hydrogen") ||
                    lowerDesc.contains("reasoning")
                ) {
                    capabilities += ModelCapability.REASONING
                }
            }
        }

        val tier = when {
            isImageGen -> ModelTier.IMAGE
            isTts -> ModelTier.AUDIO
            id.contains("flash-lite") -> ModelTier.FLASH_LITE
            id.contains("flash") -> ModelTier.FLASH
            id.contains("argon") || id.contains("pro") -> ModelTier.PRO
            else -> ModelTier.FLAGSHIP
        }

        val supportsMinimal = id.contains("flash-lite") || id.contains("nano-banana")
        val supportsLow = !isImageGen && !isTts

        val friendlyName = displayName?.takeIf { it.isNotBlank() }
            ?: id.split("-").joinToString(" ") { part ->
                part.replaceFirstChar { ch -> ch.uppercase() }
            }

        val friendlyDesc = description?.takeIf { it.isNotBlank() } ?: when (tier) {
            ModelTier.IMAGE -> "Native Gemini image generation and visual editing model."
            ModelTier.AUDIO -> "Low-latency Gemini speech synthesis and audio output model."
            ModelTier.FLASH_LITE -> "Ultra-fast, lightweight multimodal Gemini model for low-latency tasks."
            ModelTier.FLASH -> "Fast multimodal Gemini Flash model for text, image, audio, and video tasks."
            ModelTier.PRO -> "Advanced Pro-tier Gemini model built for complex coding, math, and reasoning."
            ModelTier.FLAGSHIP -> "Balanced flagship multimodal Gemini model for everyday intelligence."
            ModelTier.OFFLINE_ONNX -> "Private on-device ONNX model running without internet."
        }

        return AiModelInfo(
            id = id,
            displayName = friendlyName,
            description = friendlyDesc,
            provider = ModelProvider.GEMINI_CLOUD,
            tier = tier,
            capabilities = capabilities,
            supportsThinkingLow = supportsLow,
            supportsThinkingMinimal = supportsMinimal,
            requiresBilling = isImageGen || tier == ModelTier.PRO,
            isAvailable = true,
            sourceLabel = sourceLabel,
            lastVerifiedAt = System.currentTimeMillis()
        )
    }

    fun buildOfflineOnnxModel(customName: String? = null): AiModelInfo {
        val subtitle = if (!customName.isNullOrBlank()) {
            "Running custom local ONNX weights ($customName) completely on-device without internet."
        } else {
            "Independently trained on-device ONNX model ready 100% offline. Import your custom .onnx file in Settings anytime."
        }
        return AiModelInfo(
            id = OFFLINE_ONNX_MODEL_ID,
            displayName = "My AI Offline",
            description = subtitle,
            provider = ModelProvider.LOCAL_ONNX,
            tier = ModelTier.OFFLINE_ONNX,
            capabilities = setOf(ModelCapability.TEXT, ModelCapability.OFFLINE),
            supportsThinkingLow = false,
            supportsThinkingMinimal = false,
            requiresBilling = false,
            isAvailable = true,
            sourceLabel = "On-Device ONNX Runtime",
            lastVerifiedAt = System.currentTimeMillis()
        )
    }

    /**
     * Latest supported Gemini 3.x / 4.x model family (zero deprecated IDs).
     */
    fun verifiedCuratedCatalog(customOnnxName: String? = null): List<AiModelInfo> {
        val now = System.currentTimeMillis()
        return listOf(
            AiModelInfo(
                id = "gemini-4-hydrogen",
                displayName = "Gemini 4 Hydrogen",
                description = "Default flagship model balancing speed and deep intelligence across chat, code, vision, audio, and video.",
                provider = ModelProvider.GEMINI_CLOUD,
                tier = ModelTier.FLAGSHIP,
                capabilities = setOf(
                    ModelCapability.TEXT,
                    ModelCapability.IMAGE_INPUT,
                    ModelCapability.AUDIO_INPUT,
                    ModelCapability.VIDEO_INPUT,
                    ModelCapability.REASONING
                ),
                supportsThinkingLow = true,
                supportsThinkingMinimal = false,
                requiresBilling = false,
                sourceLabel = "Firebase AI Logic",
                lastVerifiedAt = now
            ),
            AiModelInfo(
                id = "gemini-3.8-flash",
                displayName = "Gemini 3.8 Flash",
                description = "Versatile multimodal Flash model for rapid reasoning, document analysis, vision, audio, and video Q&A.",
                provider = ModelProvider.GEMINI_CLOUD,
                tier = ModelTier.FLASH,
                capabilities = setOf(
                    ModelCapability.TEXT,
                    ModelCapability.IMAGE_INPUT,
                    ModelCapability.AUDIO_INPUT,
                    ModelCapability.VIDEO_INPUT,
                    ModelCapability.REASONING
                ),
                supportsThinkingLow = true,
                supportsThinkingMinimal = false,
                requiresBilling = false,
                sourceLabel = "Firebase AI Logic",
                lastVerifiedAt = now
            ),
            AiModelInfo(
                id = "gemini-3.5-flash-lite",
                displayName = "Gemini 3.5 Flash-Lite",
                description = "Ultra-fast, lightweight Flash-Lite model ideal for instant responses, summaries, and resilient automatic failover.",
                provider = ModelProvider.GEMINI_CLOUD,
                tier = ModelTier.FLASH_LITE,
                capabilities = setOf(
                    ModelCapability.TEXT,
                    ModelCapability.IMAGE_INPUT,
                    ModelCapability.AUDIO_INPUT,
                    ModelCapability.VIDEO_INPUT
                ),
                supportsThinkingLow = true,
                supportsThinkingMinimal = true,
                requiresBilling = false,
                sourceLabel = "Firebase AI Logic",
                lastVerifiedAt = now
            ),
            AiModelInfo(
                id = "gemini-4-argon",
                displayName = "Gemini 4 Argon (Pro)",
                description = "Highest-capability Pro-class model for advanced STEM reasoning, complex coding, architecture, and deep analysis.",
                provider = ModelProvider.GEMINI_CLOUD,
                tier = ModelTier.PRO,
                capabilities = setOf(
                    ModelCapability.TEXT,
                    ModelCapability.IMAGE_INPUT,
                    ModelCapability.AUDIO_INPUT,
                    ModelCapability.VIDEO_INPUT,
                    ModelCapability.REASONING
                ),
                supportsThinkingLow = true,
                supportsThinkingMinimal = false,
                requiresBilling = true,
                sourceLabel = "Firebase AI Logic",
                lastVerifiedAt = now
            ),
            AiModelInfo(
                id = "gemini-nano-banana-2.1",
                displayName = "Gemini Nano Banana 2.1",
                description = "Default high-speed native image generation and visual editing model (1K–4K) from text, image, or video prompts.",
                provider = ModelProvider.GEMINI_CLOUD,
                tier = ModelTier.IMAGE,
                capabilities = setOf(
                    ModelCapability.TEXT,
                    ModelCapability.IMAGE_INPUT,
                    ModelCapability.IMAGE_GENERATION,
                    ModelCapability.VIDEO_INPUT
                ),
                supportsThinkingLow = false,
                supportsThinkingMinimal = true,
                requiresBilling = true,
                sourceLabel = "Firebase AI Logic",
                lastVerifiedAt = now
            ),
            AiModelInfo(
                id = "gemini-3-pro-image",
                displayName = "Gemini 3 Pro Image",
                description = "Studio-grade native image creation and editing for pro assets, complex compositions, and crisp text rendering.",
                provider = ModelProvider.GEMINI_CLOUD,
                tier = ModelTier.IMAGE,
                capabilities = setOf(
                    ModelCapability.TEXT,
                    ModelCapability.IMAGE_INPUT,
                    ModelCapability.IMAGE_GENERATION
                ),
                supportsThinkingLow = false,
                supportsThinkingMinimal = false,
                requiresBilling = true,
                sourceLabel = "Firebase AI Logic",
                lastVerifiedAt = now
            ),
            AiModelInfo(
                id = "gemini-3.1-flash-lite-image",
                displayName = "Gemini 3.1 Flash-Lite Image",
                description = "Ultra-low latency image generation and editing optimized for fast interactive creative iteration.",
                provider = ModelProvider.GEMINI_CLOUD,
                tier = ModelTier.IMAGE,
                capabilities = setOf(
                    ModelCapability.TEXT,
                    ModelCapability.IMAGE_INPUT,
                    ModelCapability.IMAGE_GENERATION,
                    ModelCapability.VIDEO_INPUT
                ),
                supportsThinkingLow = false,
                supportsThinkingMinimal = true,
                requiresBilling = true,
                sourceLabel = "Firebase AI Logic",
                lastVerifiedAt = now
            ),
            AiModelInfo(
                id = "gemini-3.1-flash-tts-preview",
                displayName = "Gemini 3.1 Flash TTS",
                description = "Expressive, low-latency text-to-speech audio generation directly from conversational text prompts.",
                provider = ModelProvider.GEMINI_CLOUD,
                tier = ModelTier.AUDIO,
                capabilities = setOf(
                    ModelCapability.TEXT,
                    ModelCapability.AUDIO_GENERATION
                ),
                supportsThinkingLow = false,
                supportsThinkingMinimal = false,
                requiresBilling = false,
                sourceLabel = "Firebase AI Logic",
                lastVerifiedAt = now
            ),
            buildOfflineOnnxModel(customOnnxName)
        )
    }
}
