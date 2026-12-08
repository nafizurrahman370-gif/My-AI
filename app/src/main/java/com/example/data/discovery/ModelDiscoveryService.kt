package com.example.data.discovery

import android.util.Log
import com.example.model.AiModelInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

private const val TAG = "ModelDiscoveryService"
private const val OFFICIAL_FIREBASE_MODELS_DOC_URL =
    "https://firebase.google.com/docs/ai-logic/models.md.txt"

data class ModelDiscoveryResult(
    val models: List<AiModelInfo>,
    val sourceLabel: String,
    val discoveredFromNetwork: Boolean,
    val warningMessage: String? = null
)

/**
 * Dynamically discovers available Gemini models without ever embedding a Gemini API key
 * inside the Android APK. Supports:
 * 1. User's optional secure backend proxy exposing Google's `/v1beta/models` JSON schema.
 * 2. Google's official Firebase AI Logic live model registry (`models.md.txt`).
 * 3. Graceful offline fallback keeping the cached catalog + My AI Offline ONNX model ready.
 */
class ModelDiscoveryService(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
) {
    private val modelIdPattern = Regex(
        """\b(gemini-(?:[3-9](?:\.\d+)?-[a-z0-9-]+|nano-banana-[a-z0-9.-]+))\b""",
        RegexOption.IGNORE_CASE
    )

    suspend fun discoverModels(
        customBackendUrl: String,
        authHeaderName: String,
        clientAlias: String,
        customOnnxName: String?,
        offlineOnlyMode: Boolean
    ): ModelDiscoveryResult = withContext(Dispatchers.IO) {
        val baseline = ModelCapabilityClassifier.verifiedCuratedCatalog(customOnnxName)
        if (offlineOnlyMode) {
            return@withContext ModelDiscoveryResult(
                models = baseline,
                sourceLabel = "Offline-Only Mode (Local Cache)",
                discoveredFromNetwork = false
            )
        }

        // 1. If a custom secure backend proxy URL is configured, query its Gemini models endpoint first
        if (customBackendUrl.isNotBlank()) {
            val proxyResult = fetchFromCustomBackend(
                baseUrl = customBackendUrl,
                authHeaderName = authHeaderName,
                clientAlias = clientAlias,
                customOnnxName = customOnnxName
            )
            if (proxyResult != null) {
                return@withContext proxyResult
            }
        }

        // 2. Discover live models from Google's official Firebase AI Logic models registry
        val registryResult = fetchFromOfficialGoogleRegistry(customOnnxName)
        if (registryResult != null) {
            return@withContext registryResult
        }

        // 3. Graceful fallback if offline or network unreachable
        ModelDiscoveryResult(
            models = baseline,
            sourceLabel = "Cached Catalog (Network Unavailable)",
            discoveredFromNetwork = false,
            warningMessage = "Could not reach Google model registry. Showing verified cached models and My AI Offline."
        )
    }

    suspend fun testCustomBackendHealth(
        baseUrl: String,
        authHeaderName: String,
        clientAlias: String
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val endpoint = buildModelsEndpoint(baseUrl)
            val requestBuilder = Request.Builder().url(endpoint).get()
            if (clientAlias.isNotBlank()) {
                requestBuilder.header(authHeaderName.ifBlank { "X-App-Client" }, clientAlias)
            }
            httpClient.newCall(requestBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException("Backend responded with HTTP ${response.code}")
                    )
                }
                val body = response.body?.string().orEmpty()
                val parsedCount = parseGeminiModelsJson(body, "Custom Secure Backend").size
                Result.success("Connected ($parsedCount compatible Gemini models discovered)")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Backend health check failed", e)
            Result.failure(e)
        }
    }

    private fun fetchFromCustomBackend(
        baseUrl: String,
        authHeaderName: String,
        clientAlias: String,
        customOnnxName: String?
    ): ModelDiscoveryResult? {
        return try {
            val endpoint = buildModelsEndpoint(baseUrl)
            val builder = Request.Builder().url(endpoint).get()
            if (clientAlias.isNotBlank()) {
                builder.header(authHeaderName.ifBlank { "X-App-Client" }, clientAlias)
            }
            httpClient.newCall(builder.build()).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.w(TAG, "Custom backend returned HTTP ${response.code}")
                    return null
                }
                val body = response.body?.string().orEmpty()
                val discovered = parseGeminiModelsJson(body, "Secure Backend API")
                if (discovered.isEmpty()) return null
                val merged = mergeWithOfflineAndBaseline(discovered, customOnnxName)
                ModelDiscoveryResult(
                    models = merged,
                    sourceLabel = "Secure Backend API (${discovered.size} live)",
                    discoveredFromNetwork = true
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Custom backend discovery failed; falling back to Google registry", e)
            null
        }
    }

    private fun fetchFromOfficialGoogleRegistry(customOnnxName: String?): ModelDiscoveryResult? {
        return try {
            val request = Request.Builder()
                .url(OFFICIAL_FIREBASE_MODELS_DOC_URL)
                .header("Accept", "text/plain, text/markdown")
                .get()
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.w(TAG, "Official registry returned HTTP ${response.code}")
                    return null
                }
                val text = response.body?.string().orEmpty()
                val foundIds = modelIdPattern.findAll(text)
                    .map { it.groupValues[1].lowercase().trimEnd('.', ',', '`') }
                    .distinct()
                    .filterNot { ModelCapabilityClassifier.isDeprecatedOrUnsupported(it) }
                    .toList()

                if (foundIds.isEmpty()) return null

                val discovered = foundIds.mapNotNull { id ->
                    ModelCapabilityClassifier.classifyModel(
                        rawId = id,
                        sourceLabel = "Google Gemini Registry"
                    )
                }
                val merged = mergeWithOfflineAndBaseline(discovered, customOnnxName)
                ModelDiscoveryResult(
                    models = merged,
                    sourceLabel = "Google Gemini Registry (${discovered.size} live)",
                    discoveredFromNetwork = true
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Official Google registry discovery failed", e)
            null
        }
    }

    private fun parseGeminiModelsJson(rawJson: String, sourceLabel: String): List<AiModelInfo> {
        val root = JSONObject(rawJson)
        val array = root.optJSONArray("models") ?: return emptyList()
        val result = mutableListOf<AiModelInfo>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val name = obj.optString("name", "")
            val displayName = obj.optString("displayName", "").takeIf { it.isNotBlank() }
            val description = obj.optString("description", "").takeIf { it.isNotBlank() }
            val methodsJson = obj.optJSONArray("supportedGenerationMethods")
            val methods = mutableListOf<String>()
            if (methodsJson != null) {
                for (m in 0 until methodsJson.length()) {
                    methods += methodsJson.optString(m)
                }
            }
            val model = ModelCapabilityClassifier.classifyModel(
                rawId = name,
                displayName = displayName,
                description = description,
                supportedMethods = methods,
                sourceLabel = sourceLabel
            )
            if (model != null) {
                result += model
            }
        }
        return result
    }

    private fun mergeWithOfflineAndBaseline(
        discovered: List<AiModelInfo>,
        customOnnxName: String?
    ): List<AiModelInfo> {
        val byId = LinkedHashMap<String, AiModelInfo>()
        // Keep curated supported models first in intentional order, updating metadata if discovered live
        val discoveredById = discovered.associateBy { it.id }
        for (base in ModelCapabilityClassifier.verifiedCuratedCatalog(customOnnxName)) {
            if (base.isOffline) continue
            val live = discoveredById[base.id]
            byId[base.id] = live?.copy(
                displayName = base.displayName,
                description = base.description,
                sourceLabel = live.sourceLabel
            ) ?: base
        }
        // Append any newly discovered non-deprecated Gemini models from the live API
        for (model in discovered) {
            if (!byId.containsKey(model.id)) {
                byId[model.id] = model
            }
        }
        // Always include My AI Offline (ONNX) so offline usage is always selectable
        val offline = ModelCapabilityClassifier.buildOfflineOnnxModel(customOnnxName)
        byId[offline.id] = offline
        return byId.values.toList()
    }

    private fun buildModelsEndpoint(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return when {
            trimmed.endsWith("/models") -> trimmed
            trimmed.endsWith("/v1beta") || trimmed.endsWith("/v1") -> "$trimmed/models"
            else -> "$trimmed/v1beta/models"
        }
    }
}
