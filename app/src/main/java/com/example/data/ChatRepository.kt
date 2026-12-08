package com.example.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.ai.AiGenerationResult
import com.example.ai.GeminiAiEngine
import com.example.ai.OnnxOfflineEngine
import com.example.data.discovery.ModelCapabilityClassifier
import com.example.data.discovery.ModelDiscoveryResult
import com.example.data.discovery.ModelDiscoveryService
import com.example.data.local.AppDatabase
import com.example.data.local.CachedModelEntity
import com.example.data.local.ConversationEntity
import com.example.data.local.MessageEntity
import com.example.data.local.UsageLogEntity
import com.example.data.local.UserPreferencesRepository
import com.example.model.AiModelInfo
import com.example.model.ChatMessage
import com.example.model.ConversationSummary
import com.example.model.MAX_INLINE_MEDIA_BYTES
import com.example.model.MediaAttachment
import com.example.model.MediaKind
import com.example.model.MessageRole
import com.example.model.ModelCapability
import com.example.model.ModelProvider
import com.example.model.ModelTier
import com.example.model.ModelUsageStat
import com.example.model.OnnxEngineStatus
import com.example.model.ThemePreference
import com.example.model.UsageOverview
import com.example.model.UserPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class ChatRepository(
    private val context: Context,
    private val database: AppDatabase,
    private val preferencesRepository: UserPreferencesRepository,
    private val discoveryService: ModelDiscoveryService,
    private val geminiEngine: GeminiAiEngine,
    private val onnxEngine: OnnxOfflineEngine
) {
    private val conversationDao = database.conversationDao()
    private val messageDao = database.messageDao()
    private val modelCatalogDao = database.modelCatalogDao()
    private val usageLogDao = database.usageLogDao()

    val preferencesFlow: Flow<UserPreferences> = preferencesRepository.preferencesFlow

    val onnxStatus: StateFlow<OnnxEngineStatus> = onnxEngine.status

    val conversationsFlow: Flow<List<ConversationSummary>> =
        conversationDao.observeConversations().map { rows ->
            rows.map { row ->
                ConversationSummary(
                    id = row.id,
                    title = row.title,
                    updatedAt = row.updatedAt,
                    lastModelId = row.lastModelId,
                    messageCount = row.messageCount
                )
            }
        }

    val modelsFlow: Flow<List<AiModelInfo>> =
        modelCatalogDao.observeModels().map { entities ->
            if (entities.isEmpty()) {
                ModelCapabilityClassifier.verifiedCuratedCatalog()
            } else {
                entities.map { it.toDomain() }
            }
        }

    val usageOverviewFlow: Flow<UsageOverview> =
        usageLogDao.observeAllLogs().map { logs ->
            if (logs.isEmpty()) {
                UsageOverview()
            } else {
                val total = logs.size
                val success = logs.count { it.isSuccess }
                val failed = total - success
                val tokens = logs.sumOf { (it.inputTokens + it.outputTokens).toLong() }
                val avgLatency = logs.map { it.latencyMs }.average().toLong()
                val offlineCount = logs.count { it.provider == ModelProvider.LOCAL_ONNX.name }
                val cloudCount = total - offlineCount

                val perModel = logs.groupBy { it.modelId }.map { (modelId, group) ->
                    ModelUsageStat(
                        modelId = modelId,
                        modelName = group.first().modelName,
                        requestCount = group.size,
                        successCount = group.count { it.isSuccess },
                        errorCount = group.count { !it.isSuccess },
                        totalTokens = group.sumOf { (it.inputTokens + it.outputTokens).toLong() },
                        avgLatencyMs = group.map { it.latencyMs }.average().toLong()
                    )
                }.sortedByDescending { it.requestCount }

                UsageOverview(
                    totalRequests = total,
                    successfulRequests = success,
                    failedRequests = failed,
                    totalEstimatedTokens = tokens,
                    avgLatencyMs = avgLatency,
                    offlineRequests = offlineCount,
                    cloudRequests = cloudCount,
                    perModelStats = perModel
                )
            }
        }

    fun observeMessages(conversationId: Long): Flow<List<ChatMessage>> =
        messageDao.observeMessages(conversationId).map { list ->
            list.map { it.toDomain() }
        }

    suspend fun initializeOfflineEngine() {
        val prefs = preferencesRepository.preferencesFlow.first()
        onnxEngine.initialize(prefs.customOnnxPath, prefs.customOnnxName)
    }

    suspend fun seedCatalogIfEmpty() {
        val existing = modelCatalogDao.getModelsOnce()
        if (existing.isEmpty()) {
            val prefs = preferencesRepository.preferencesFlow.first()
            val curated = ModelCapabilityClassifier.verifiedCuratedCatalog(
                prefs.customOnnxName.takeIf { it.isNotBlank() }
            )
            persistModelCatalog(curated)
        }
    }

    suspend fun refreshModelsFromApi(): ModelDiscoveryResult {
        val prefs = preferencesRepository.preferencesFlow.first()
        val result = discoveryService.discoverModels(
            customBackendUrl = prefs.customBackendUrl,
            authHeaderName = prefs.backendAuthHeaderName,
            clientAlias = prefs.backendClientAlias,
            customOnnxName = prefs.customOnnxName.takeIf { it.isNotBlank() },
            offlineOnlyMode = prefs.offlineOnlyMode
        )
        persistModelCatalog(result.models)
        preferencesRepository.recordModelSync(System.currentTimeMillis(), result.sourceLabel)
        return result
    }

    private suspend fun persistModelCatalog(models: List<AiModelInfo>) {
        val entities = models.mapIndexed { idx, m -> m.toEntity(sortOrder = idx) }
        modelCatalogDao.upsertAll(entities)
        if (entities.isNotEmpty()) {
            modelCatalogDao.pruneModelsNotIn(entities.map { it.id })
        }
    }

    suspend fun createConversation(initialModelId: String, title: String = "New conversation"): Long {
        val now = System.currentTimeMillis()
        return conversationDao.insertConversation(
            ConversationEntity(
                title = title,
                createdAt = now,
                updatedAt = now,
                lastModelId = initialModelId
            )
        )
    }

    suspend fun deleteConversation(conversationId: Long) {
        conversationDao.deleteConversation(conversationId)
    }

    suspend fun addMessage(message: ChatMessage): Long {
        val id = messageDao.insertMessage(message.toEntity())
        val conv = conversationDao.getById(message.conversationId)
        val now = System.currentTimeMillis()
        if (conv != null && conv.title == "New conversation" && message.role == MessageRole.USER && message.text.isNotBlank()) {
            val newTitle = message.text.replace("\n", " ").trim().take(42)
            conversationDao.updateConversationMeta(message.conversationId, newTitle, now, message.modelId)
        } else {
            conversationDao.touchConversation(message.conversationId, now, message.modelId)
        }
        return id
    }

    suspend fun getMessagesOnce(conversationId: Long): List<ChatMessage> =
        messageDao.getMessagesOnce(conversationId).map { it.toDomain() }

    suspend fun generateResponse(
        modelInfo: AiModelInfo,
        history: List<ChatMessage>,
        prompt: String,
        attachment: MediaAttachment?,
        onStreamChunk: (String) -> Unit
    ): AiGenerationResult {
        return if (modelInfo.isOffline) {
            onnxEngine.generateOfflineResponse(prompt, history, onStreamChunk)
        } else {
            geminiEngine.generateChatResponse(modelInfo, history, prompt, attachment, onStreamChunk)
        }
    }

    suspend fun logUsage(
        modelInfo: AiModelInfo,
        effectiveModelId: String,
        effectiveModelName: String,
        inputTokens: Int,
        outputTokens: Int,
        latencyMs: Long,
        isSuccess: Boolean,
        errorCategory: String? = null
    ) {
        usageLogDao.insertLog(
            UsageLogEntity(
                modelId = effectiveModelId,
                modelName = effectiveModelName,
                provider = modelInfo.provider.name,
                inputTokens = inputTokens,
                outputTokens = outputTokens,
                latencyMs = latencyMs,
                isSuccess = isSuccess,
                errorCategory = errorCategory
            )
        )
    }

    suspend fun resetUsageLogs() {
        usageLogDao.clearLogs()
    }

    suspend fun setThemePreference(theme: ThemePreference) {
        preferencesRepository.setThemePreference(theme)
    }

    suspend fun setDefaultModelId(modelId: String) {
        preferencesRepository.setDefaultModelId(modelId)
    }

    suspend fun setOfflineOnlyMode(enabled: Boolean) {
        preferencesRepository.setOfflineOnlyMode(enabled)
    }

    suspend fun saveCustomBackendConfig(url: String, headerName: String, clientAlias: String) {
        preferencesRepository.setCustomBackendConfig(url, headerName, clientAlias)
    }

    suspend fun testCustomBackend(url: String, headerName: String, clientAlias: String): Result<String> {
        return discoveryService.testCustomBackendHealth(url, headerName, clientAlias)
    }

    suspend fun importOnnxModelFromUri(uri: Uri): Result<OnnxEngineStatus> = withContext(Dispatchers.IO) {
        try {
            val displayName = resolveDisplayName(uri) ?: "custom_model.onnx"
            val dir = File(context.filesDir, "onnx").apply { mkdirs() }
            val destFile = File(dir, "imported_my_ai.onnx")
            context.contentResolver.openInputStream(uri)?.use { input ->
                destFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            } ?: return@withContext Result.failure(IllegalArgumentException("Could not open selected file."))

            preferencesRepository.setCustomOnnxModel(destFile.absolutePath, displayName)
            onnxEngine.initialize(destFile.absolutePath, displayName)

            // Update catalog description for My AI Offline
            val updatedOffline = ModelCapabilityClassifier.buildOfflineOnnxModel(displayName)
            modelCatalogDao.upsertAll(listOf(updatedOffline.toEntity(sortOrder = 99)))

            val status = onnxEngine.status.value
            if (status.loadError != null) {
                Result.failure(IllegalStateException(status.loadError))
            } else {
                Result.success(status)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun resetCustomOnnxModel() = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, "onnx")
        File(dir, "imported_my_ai.onnx").delete()
        preferencesRepository.clearCustomOnnxModel()
        onnxEngine.initialize(null, null)
        val defaultOffline = ModelCapabilityClassifier.buildOfflineOnnxModel(null)
        modelCatalogDao.upsertAll(listOf(defaultOffline.toEntity(sortOrder = 99)))
    }

    suspend fun importAttachment(uri: Uri, expectedKind: MediaKind): Result<MediaAttachment> =
        withContext(Dispatchers.IO) {
            try {
                val resolver = context.contentResolver
                val mimeType = resolver.getType(uri) ?: when (expectedKind) {
                    MediaKind.IMAGE -> "image/jpeg"
                    MediaKind.VIDEO -> "video/mp4"
                    MediaKind.AUDIO -> "audio/mpeg"
                }
                val displayName = resolveDisplayName(uri) ?: "${expectedKind.name.lowercase()}_${System.currentTimeMillis()}"
                val dir = File(context.filesDir, "attachments").apply { mkdirs() }
                val file = File(dir, "${UUID.randomUUID()}_${displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")}")

                resolver.openInputStream(uri)?.use { input ->
                    file.outputStream().use { output ->
                        val buffer = ByteArray(8192)
                        var total = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            total += read
                            if (total > MAX_INLINE_MEDIA_BYTES) {
                                output.close()
                                file.delete()
                                return@withContext Result.failure(
                                    IllegalArgumentException("Attachment exceeds 20 MB inline limit.")
                                )
                            }
                            output.write(buffer, 0, read)
                        }
                    }
                } ?: return@withContext Result.failure(IllegalArgumentException("Could not read selected file."))

                Result.success(
                    MediaAttachment(
                        uriString = uri.toString(),
                        localPath = file.absolutePath,
                        mimeType = mimeType,
                        displayName = displayName,
                        sizeBytes = file.length(),
                        kind = expectedKind
                    )
                )
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private fun resolveDisplayName(uri: Uri): String? {
        return context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }

    private fun MessageEntity.toDomain() = ChatMessage(
        id = id,
        conversationId = conversationId,
        role = if (role == MessageRole.USER.name) MessageRole.USER else MessageRole.ASSISTANT,
        text = text,
        modelId = modelId,
        modelName = modelName,
        timestamp = timestamp,
        attachmentPath = attachmentPath,
        attachmentMimeType = attachmentMimeType,
        attachmentName = attachmentName,
        attachmentKind = attachmentKind?.let { k -> MediaKind.entries.firstOrNull { it.name == k } },
        generatedImagePath = generatedImagePath,
        generatedAudioPath = generatedAudioPath,
        isError = isError,
        latencyMs = latencyMs,
        estimatedTokens = estimatedTokens
    )

    private fun ChatMessage.toEntity() = MessageEntity(
        id = id,
        conversationId = conversationId,
        role = role.name,
        text = text,
        modelId = modelId,
        modelName = modelName,
        timestamp = timestamp,
        attachmentPath = attachmentPath,
        attachmentMimeType = attachmentMimeType,
        attachmentName = attachmentName,
        attachmentKind = attachmentKind?.name,
        generatedImagePath = generatedImagePath,
        generatedAudioPath = generatedAudioPath,
        isError = isError,
        latencyMs = latencyMs,
        estimatedTokens = estimatedTokens
    )

    private fun CachedModelEntity.toDomain(): AiModelInfo {
        val caps = capabilitiesCsv.split(",")
            .mapNotNull { token -> ModelCapability.entries.firstOrNull { it.name == token } }
            .toSet()
        return AiModelInfo(
            id = id,
            displayName = displayName,
            description = description,
            provider = ModelProvider.entries.firstOrNull { it.name == provider } ?: ModelProvider.GEMINI_CLOUD,
            tier = ModelTier.entries.firstOrNull { it.name == tier } ?: ModelTier.FLASH,
            capabilities = caps,
            supportsThinkingLow = supportsThinkingLow,
            supportsThinkingMinimal = supportsThinkingMinimal,
            requiresBilling = requiresBilling,
            isAvailable = isAvailable,
            sourceLabel = sourceLabel,
            lastVerifiedAt = lastVerifiedAt
        )
    }

    private fun AiModelInfo.toEntity(sortOrder: Int) = CachedModelEntity(
        id = id,
        displayName = displayName,
        description = description,
        provider = provider.name,
        tier = tier.name,
        capabilitiesCsv = capabilities.joinToString(",") { it.name },
        supportsThinkingLow = supportsThinkingLow,
        supportsThinkingMinimal = supportsThinkingMinimal,
        requiresBilling = requiresBilling,
        isAvailable = isAvailable,
        sourceLabel = sourceLabel,
        lastVerifiedAt = lastVerifiedAt,
        sortOrder = sortOrder
    )
}
