package com.example.ui

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.AppCheckDiagnostic
import com.example.ai.AppCheckDiagnosticsStore
import com.example.ai.GeminiAiEngine
import com.example.ai.NetworkMonitor
import com.example.ai.OnnxOfflineEngine
import com.example.data.ChatRepository
import com.example.data.discovery.ModelCapabilityClassifier
import com.example.data.discovery.ModelDiscoveryService
import com.example.data.local.AppDatabase
import com.example.data.local.UserPreferencesRepository
import com.example.model.AiModelInfo
import com.example.model.ChatMessage
import com.example.model.ConversationSummary
import com.example.model.DEFAULT_GEMINI_MODEL_ID
import com.example.model.MediaAttachment
import com.example.model.MediaKind
import com.example.model.MessageRole
import com.example.model.OFFLINE_ONNX_MODEL_ID
import com.example.model.OnnxEngineStatus
import com.example.model.ThemePreference
import com.example.model.UsageOverview
import com.example.model.UserPreferences
import com.example.update.AppReleaseInfo
import com.example.update.AppUpdateManager
import com.example.update.GitHubReleasesClient
import com.example.update.InstalledAppVersion
import com.example.update.UpdateUiState
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.ServerException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val TAG = "MyAiViewModel"

sealed interface GenerationUiState {
    data object Idle : GenerationUiState
    data class Loading(
        val modelName: String,
        val isImageGen: Boolean = false,
        val isAudioGen: Boolean = false,
        val elapsedSeconds: Int = 0
    ) : GenerationUiState
    data class Streaming(
        val modelName: String,
        val partialText: String
    ) : GenerationUiState
    data class Error(
        val message: String,
        val canSwitchOffline: Boolean = false,
        val isUnsupportedModel: Boolean = false
    ) : GenerationUiState
}

@OptIn(ExperimentalCoroutinesApi::class)
class MyAiViewModel(application: Application) : AndroidViewModel(application) {

    private val networkMonitor = NetworkMonitor(application)
    private val onnxEngine = OnnxOfflineEngine(application)
    private val preferencesRepository = UserPreferencesRepository(application)
    private val repository = ChatRepository(
        context = application,
        database = AppDatabase.getInstance(application),
        preferencesRepository = preferencesRepository,
        discoveryService = ModelDiscoveryService(),
        geminiEngine = GeminiAiEngine(application),
        onnxEngine = onnxEngine
    )
    private val updateManager = AppUpdateManager(
        context = application,
        preferencesRepository = preferencesRepository
    )

    val preferences: StateFlow<UserPreferences> = repository.preferencesFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = UserPreferences()
    )

    val models: StateFlow<List<AiModelInfo>> = repository.modelsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ModelCapabilityClassifier.verifiedCuratedCatalog()
    )

    val conversations: StateFlow<List<ConversationSummary>> = repository.conversationsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val usageOverview: StateFlow<UsageOverview> = repository.usageOverviewFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = UsageOverview()
    )

    val onnxStatus: StateFlow<OnnxEngineStatus> = repository.onnxStatus
    val isOnline: StateFlow<Boolean> = networkMonitor.isOnline

    private val _activeConversationId = MutableStateFlow<Long?>(null)
    val activeConversationId: StateFlow<Long?> = _activeConversationId.asStateFlow()

    val messages: StateFlow<List<ChatMessage>> = _activeConversationId
        .flatMapLatest { convId ->
            if (convId == null) flowOf(emptyList()) else repository.observeMessages(convId)
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    private val _selectedModelId = MutableStateFlow(DEFAULT_GEMINI_MODEL_ID)
    val selectedModelId: StateFlow<String> = _selectedModelId.asStateFlow()

    val selectedModel: StateFlow<AiModelInfo> = combine(models, selectedModelId) { list, id ->
        list.firstOrNull { it.id == id }
            ?: list.firstOrNull { it.id == DEFAULT_GEMINI_MODEL_ID }
            ?: list.first()
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ModelCapabilityClassifier.verifiedCuratedCatalog().first()
    )

    private val _generationState = MutableStateFlow<GenerationUiState>(GenerationUiState.Idle)
    val generationState: StateFlow<GenerationUiState> = _generationState.asStateFlow()

    private val _pendingAttachment = MutableStateFlow<MediaAttachment?>(null)
    val pendingAttachment: StateFlow<MediaAttachment?> = _pendingAttachment.asStateFlow()

    private val _isRefreshingModels = MutableStateFlow(false)
    val isRefreshingModels: StateFlow<Boolean> = _isRefreshingModels.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _backendTestStatus = MutableStateFlow<String?>(null)
    val backendTestStatus: StateFlow<String?> = _backendTestStatus.asStateFlow()

    private val _updateUiState = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val updateUiState: StateFlow<UpdateUiState> = _updateUiState.asStateFlow()

    private val _releaseHistory = MutableStateFlow<List<AppReleaseInfo>>(emptyList())
    val releaseHistory: StateFlow<List<AppReleaseInfo>> = _releaseHistory.asStateFlow()

    private val _isLoadingReleaseHistory = MutableStateFlow(false)
    val isLoadingReleaseHistory: StateFlow<Boolean> = _isLoadingReleaseHistory.asStateFlow()

    val installedVersion: InstalledAppVersion = updateManager.getInstalledVersion()

    private var activeGenerationJob: Job? = null
    private var activeDownloadJob: Job? = null
    private var lastUserPrompt: String = ""
    private var lastUserAttachment: MediaAttachment? = null

    val appCheckDiagnostic: AppCheckDiagnostic
        get() = AppCheckDiagnosticsStore.status

    init {
        viewModelScope.launch {
            repository.seedCatalogIfEmpty()
            repository.initializeOfflineEngine()
            val prefs = repository.preferencesFlow.first()
            _selectedModelId.value = if (prefs.offlineOnlyMode || !networkMonitor.checkCurrentlyOnline()) {
                if (prefs.offlineOnlyMode) OFFLINE_ONNX_MODEL_ID else prefs.defaultModelId
            } else {
                prefs.defaultModelId
            }
            val existingConversations = repository.conversationsFlow.first()
            if (existingConversations.isNotEmpty()) {
                _activeConversationId.value = existingConversations.first().id
            } else {
                _activeConversationId.value = repository.createConversation(_selectedModelId.value)
            }
            // Schedule or cancel periodic WorkManager update checks per user preference
            updateManager.syncPeriodicChecks(prefs.autoUpdateEnabled && !prefs.offlineOnlyMode)

            // Non-blocking startup checks when online
            if (!prefs.offlineOnlyMode && networkMonitor.checkCurrentlyOnline()) {
                refreshModels(silent = true)
                if (prefs.autoUpdateEnabled) {
                    checkForUpdates(userInitiated = false)
                }
            }
        }
    }

    fun selectModel(modelId: String) {
        val target = models.value.firstOrNull { it.id == modelId } ?: return
        _selectedModelId.value = target.id
        // Clear any previous error banner when user intentionally switches models, while preserving chat history!
        if (_generationState.value is GenerationUiState.Error) {
            _generationState.value = GenerationUiState.Idle
        }
        _snackbarMessage.value = "Switched to ${target.displayName} • Conversation history preserved"
    }

    fun setDefaultModel(modelId: String) {
        viewModelScope.launch {
            val target = models.value.firstOrNull { it.id == modelId } ?: return@launch
            repository.setDefaultModelId(target.id)
            _snackbarMessage.value = "${target.displayName} set as default model"
        }
    }

    fun refreshModels(silent: Boolean = false) {
        if (_isRefreshingModels.value) return
        viewModelScope.launch {
            _isRefreshingModels.value = true
            try {
                val result = repository.refreshModelsFromApi()
                if (!silent) {
                    _snackbarMessage.value = result.warningMessage
                        ?: "Refreshed ${result.models.size} models from ${result.sourceLabel}"
                }
            } catch (e: Exception) {
                Log.e(TAG, "Model discovery refresh failed", e)
                if (!silent) {
                    _snackbarMessage.value = "Model refresh failed: ${e.localizedMessage ?: "Network error"}"
                }
            } finally {
                _isRefreshingModels.value = false
            }
        }
    }

    fun startNewConversation() {
        viewModelScope.launch {
            stopGeneration()
            val prefs = preferences.value
            val startModel = if (prefs.offlineOnlyMode) OFFLINE_ONNX_MODEL_ID else prefs.defaultModelId
            _selectedModelId.value = startModel
            _pendingAttachment.value = null
            _generationState.value = GenerationUiState.Idle
            _activeConversationId.value = repository.createConversation(startModel)
        }
    }

    fun selectConversation(conversationId: Long) {
        stopGeneration()
        _pendingAttachment.value = null
        _generationState.value = GenerationUiState.Idle
        _activeConversationId.value = conversationId
    }

    fun deleteConversation(conversationId: Long) {
        viewModelScope.launch {
            repository.deleteConversation(conversationId)
            if (_activeConversationId.value == conversationId) {
                val remaining = repository.conversationsFlow.first()
                _activeConversationId.value = if (remaining.isNotEmpty()) {
                    remaining.first().id
                } else {
                    repository.createConversation(_selectedModelId.value)
                }
            }
        }
    }

    fun attachMedia(uri: Uri, kind: MediaKind) {
        viewModelScope.launch {
            val result = repository.importAttachment(uri, kind)
            result.onSuccess { attachment ->
                _pendingAttachment.value = attachment
                val active = selectedModel.value
                if (!active.supportsAttachment(kind)) {
                    val compatible = models.value.firstOrNull { it.supportsAttachment(kind) && !it.isImageGenerator }
                        ?: models.value.firstOrNull { it.supportsAttachment(kind) }
                    if (compatible != null && !preferences.value.offlineOnlyMode) {
                        _snackbarMessage.value =
                            "${active.displayName} doesn't accept ${kind.name.lowercase()} input. Tap to switch to ${compatible.displayName}."
                    }
                }
            }.onFailure { err ->
                _snackbarMessage.value = err.localizedMessage ?: "Could not attach media file."
            }
        }
    }

    fun clearAttachment() {
        _pendingAttachment.value = null
    }

    fun switchToCompatibleModelForAttachment(kind: MediaKind) {
        val candidate = models.value.firstOrNull { it.supportsAttachment(kind) && !it.isImageGenerator }
            ?: models.value.firstOrNull { it.supportsAttachment(kind) }
        if (candidate != null) {
            selectModel(candidate.id)
        }
    }

    fun sendMessage(rawPrompt: String) {
        val prompt = rawPrompt.trim()
        val attachment = _pendingAttachment.value
        if (prompt.isEmpty() && attachment == null) return
        if (activeGenerationJob?.isActive == true) return

        val model = selectedModel.value
        val prefs = preferences.value

        if (!model.isOffline) {
            if (prefs.offlineOnlyMode) {
                _generationState.value = GenerationUiState.Error(
                    message = "Offline-Only Mode is active. Switch to My AI Offline or disable Offline-Only Mode in Settings.",
                    canSwitchOffline = true
                )
                return
            }
            if (!isOnline.value) {
                _generationState.value = GenerationUiState.Error(
                    message = "You're offline. Switch to My AI Offline to keep chatting without internet.",
                    canSwitchOffline = true
                )
                return
            }
        }

        if (attachment != null && !model.supportsAttachment(attachment.kind)) {
            _generationState.value = GenerationUiState.Error(
                message = "${model.displayName} does not support ${attachment.kind.name.lowercase()} attachments. Switch to Gemini 4 Hydrogen or Gemini 3.8 Flash.",
                canSwitchOffline = false,
                isUnsupportedModel = true
            )
            return
        }

        lastUserPrompt = prompt
        lastUserAttachment = attachment
        _pendingAttachment.value = null

        activeGenerationJob = viewModelScope.launch {
            val convId = _activeConversationId.value ?: repository.createConversation(model.id).also {
                _activeConversationId.value = it
            }

            val historyBeforeTurn = repository.getMessagesOnce(convId)

            val userDisplayText = prompt.ifBlank {
                when (attachment?.kind) {
                    MediaKind.IMAGE -> "Analyze attached image"
                    MediaKind.VIDEO -> "Analyze attached video"
                    MediaKind.AUDIO -> "Analyze attached audio"
                    null -> ""
                }
            }

            repository.addMessage(
                ChatMessage(
                    conversationId = convId,
                    role = MessageRole.USER,
                    text = userDisplayText,
                    modelId = model.id,
                    modelName = model.displayName,
                    attachmentPath = attachment?.localPath,
                    attachmentMimeType = attachment?.mimeType,
                    attachmentName = attachment?.displayName,
                    attachmentKind = attachment?.kind
                )
            )

            _generationState.value = GenerationUiState.Loading(
                modelName = model.displayName,
                isImageGen = model.isImageGenerator,
                isAudioGen = model.isAudioGenerator,
                elapsedSeconds = 0
            )

            // Live elapsed timer for longer image/audio or complex reasoning turns
            val timerJob = launch {
                var sec = 0
                while (isActive) {
                    delay(1000L)
                    sec += 1
                    val current = _generationState.value
                    if (current is GenerationUiState.Loading) {
                        _generationState.value = current.copy(elapsedSeconds = sec)
                    } else {
                        break
                    }
                }
            }

            val startMs = System.currentTimeMillis()
            try {
                val result = repository.generateResponse(
                    modelInfo = model,
                    history = historyBeforeTurn,
                    prompt = userDisplayText,
                    attachment = attachment,
                    onStreamChunk = { partial ->
                        if (partial.isNotEmpty()) {
                            _generationState.value = GenerationUiState.Streaming(
                                modelName = model.displayName,
                                partialText = partial
                            )
                        } else {
                            _generationState.value = GenerationUiState.Loading(
                                modelName = "${model.displayName} (Failover)",
                                isImageGen = model.isImageGenerator,
                                isAudioGen = model.isAudioGenerator
                            )
                        }
                    }
                )
                timerJob.cancel()

                repository.addMessage(
                    ChatMessage(
                        conversationId = convId,
                        role = MessageRole.ASSISTANT,
                        text = result.text,
                        modelId = result.effectiveModelId,
                        modelName = result.effectiveModelName,
                        generatedImagePath = result.generatedImagePath,
                        generatedAudioPath = result.generatedAudioPath,
                        latencyMs = result.latencyMs,
                        estimatedTokens = result.inputTokensEstimate + result.outputTokensEstimate
                    )
                )

                repository.logUsage(
                    modelInfo = model,
                    effectiveModelId = result.effectiveModelId,
                    effectiveModelName = result.effectiveModelName,
                    inputTokens = result.inputTokensEstimate,
                    outputTokens = result.outputTokensEstimate,
                    latencyMs = result.latencyMs,
                    isSuccess = true
                )

                if (result.usedFallback) {
                    _snackbarMessage.value = "Primary model busy — completed via Gemini 3.5 Flash-Lite failover"
                }
                _generationState.value = GenerationUiState.Idle
            } catch (e: TimeoutCancellationException) {
                timerJob.cancel()
                val latency = System.currentTimeMillis() - startMs
                Log.e(TAG, "Generation timed out for ${model.id}", e)
                val msg = if (model.isImageGenerator) {
                    "Image generation timed out after 60 seconds. Please try again or switch to a faster model."
                } else {
                    "Request timed out after failover attempt. Please try again or switch to My AI Offline."
                }
                logFailure(model, latency, "TIMEOUT")
                _generationState.value = GenerationUiState.Error(
                    message = msg,
                    canSwitchOffline = !model.isOffline
                )
            } catch (e: CancellationException) {
                timerJob.cancel()
                _generationState.value = GenerationUiState.Idle
                throw e
            } catch (e: Exception) {
                timerJob.cancel()
                val latency = System.currentTimeMillis() - startMs
                Log.e(TAG, "Inference failed for ${model.id}", e)
                val (friendly, category, unsupported) = classifyError(e, model)
                logFailure(model, latency, category)
                _generationState.value = GenerationUiState.Error(
                    message = friendly,
                    canSwitchOffline = !model.isOffline,
                    isUnsupportedModel = unsupported
                )
            }
        }
    }

    fun stopGeneration() {
        activeGenerationJob?.cancel()
        activeGenerationJob = null
        if (_generationState.value is GenerationUiState.Loading || _generationState.value is GenerationUiState.Streaming) {
            _generationState.value = GenerationUiState.Idle
        }
    }

    fun retryLastMessage() {
        if (lastUserPrompt.isNotBlank() || lastUserAttachment != null) {
            _pendingAttachment.value = lastUserAttachment
            _generationState.value = GenerationUiState.Idle
            sendMessage(lastUserPrompt)
        }
    }

    fun dismissError() {
        if (_generationState.value is GenerationUiState.Error) {
            _generationState.value = GenerationUiState.Idle
        }
    }

    fun showNotice(message: String) {
        _snackbarMessage.value = message
    }

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }

    fun setThemePreference(theme: ThemePreference) {
        viewModelScope.launch { repository.setThemePreference(theme) }
    }

    fun toggleQuickTheme() {
        val next = when (preferences.value.themePreference) {
            ThemePreference.DARK -> ThemePreference.LIGHT
            ThemePreference.LIGHT -> ThemePreference.DARK
            ThemePreference.SYSTEM -> ThemePreference.DARK
        }
        setThemePreference(next)
    }

    fun setOfflineOnlyMode(enabled: Boolean) {
        viewModelScope.launch {
            repository.setOfflineOnlyMode(enabled)
            updateManager.syncPeriodicChecks(!enabled && preferences.value.autoUpdateEnabled)
            if (enabled) {
                _selectedModelId.value = OFFLINE_ONNX_MODEL_ID
                _snackbarMessage.value = "Offline-Only Mode enabled — using My AI Offline"
            } else {
                _snackbarMessage.value = "Cloud Gemini models enabled"
            }
        }
    }

    fun checkForUpdates(userInitiated: Boolean) {
        if (_updateUiState.value is UpdateUiState.Checking ||
            _updateUiState.value is UpdateUiState.Downloading ||
            _updateUiState.value is UpdateUiState.Verifying
        ) {
            return
        }
        viewModelScope.launch {
            if (userInitiated) {
                _updateUiState.value = UpdateUiState.Checking
            }
            val resultState = updateManager.checkForUpdates(
                userInitiated = userInitiated,
                isOnline = isOnline.value
            )
            _updateUiState.value = resultState
            if (userInitiated && resultState is UpdateUiState.UpToDate) {
                _snackbarMessage.value = "My AI v${resultState.installed.versionName} is up to date"
            }
        }
    }

    fun loadReleaseHistory() {
        if (_isLoadingReleaseHistory.value) return
        viewModelScope.launch {
            _isLoadingReleaseHistory.value = true
            val res = updateManager.fetchReleaseHistory()
            res.onSuccess { releases ->
                _releaseHistory.value = releases
                if (releases.isEmpty()) {
                    _snackbarMessage.value = "No published releases found in this GitHub repository."
                }
            }.onFailure { err ->
                _snackbarMessage.value = err.localizedMessage ?: "Failed to load GitHub release history."
            }
            _isLoadingReleaseHistory.value = false
        }
    }

    fun startUpdateDownload(release: AppReleaseInfo) {
        if (activeDownloadJob?.isActive == true) return
        activeDownloadJob = viewModelScope.launch {
            _updateUiState.value = UpdateUiState.Downloading(
                release = release,
                bytesDownloaded = 0L,
                totalBytes = release.apkSizeBytes,
                progress = 0f
            )
            val resultState = updateManager.downloadAndVerifyUpdate(
                release = release,
                onProgress = { downloaded, total, fraction ->
                    _updateUiState.value = UpdateUiState.Downloading(
                        release = release,
                        bytesDownloaded = downloaded,
                        totalBytes = total,
                        progress = fraction
                    )
                },
                onVerifying = {
                    _updateUiState.value = UpdateUiState.Verifying(release)
                }
            )
            _updateUiState.value = resultState
        }
    }

    fun cancelUpdateDownload() {
        activeDownloadJob?.cancel()
        activeDownloadJob = null
        val current = _updateUiState.value
        if (current is UpdateUiState.Downloading) {
            _updateUiState.value = UpdateUiState.UpdateAvailable(
                release = current.release,
                installed = installedVersion,
                showPromptDialog = false
            )
            _snackbarMessage.value = "Update download cancelled"
        }
    }

    fun remindMeLater(release: AppReleaseInfo) {
        viewModelScope.launch {
            updateManager.remindMeLater(release.tagName)
            _updateUiState.value = UpdateUiState.UpdateAvailable(
                release = release,
                installed = installedVersion,
                showPromptDialog = false
            )
            _snackbarMessage.value = "We'll remind you about ${release.tagName} tomorrow"
        }
    }

    fun reopenUpdateDialog() {
        val current = _updateUiState.value
        if (current is UpdateUiState.UpdateAvailable) {
            _updateUiState.value = current.copy(showPromptDialog = true)
        } else {
            checkForUpdates(userInitiated = true)
        }
    }

    fun dismissUpdateDialog() {
        when (val current = _updateUiState.value) {
            is UpdateUiState.UpdateAvailable -> {
                _updateUiState.value = current.copy(showPromptDialog = false)
            }
            is UpdateUiState.ReadyToInstall -> {
                _updateUiState.value = UpdateUiState.UpdateAvailable(
                    release = current.release,
                    installed = installedVersion,
                    showPromptDialog = false
                )
            }
            is UpdateUiState.Error -> {
                val rel = current.release
                _updateUiState.value = if (rel != null) {
                    UpdateUiState.UpdateAvailable(
                        release = rel,
                        installed = installedVersion,
                        showPromptDialog = false
                    )
                } else {
                    UpdateUiState.Idle
                }
            }
            else -> Unit
        }
    }

    fun setAutoUpdateEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setAutoUpdateEnabled(enabled)
            updateManager.syncPeriodicChecks(enabled && !preferences.value.offlineOnlyMode)
            _snackbarMessage.value = if (enabled) {
                "Automatic GitHub update checks enabled"
            } else {
                "Automatic update checks disabled"
            }
        }
    }

    fun saveUpdateRepoConfig(repoSlug: String, trustedCertSha256: String) {
        val trimmedRepo = repoSlug.trim()
        if (trimmedRepo.isNotEmpty() && !GitHubReleasesClient.isValidRepoSlug(trimmedRepo)) {
            _snackbarMessage.value = "Enter a valid GitHub repo slug like username/my-ai-android"
            return
        }
        viewModelScope.launch {
            preferencesRepository.setUpdateRepositoryConfig(trimmedRepo, trustedCertSha256)
            preferencesRepository.clearRemindLater()
            _snackbarMessage.value = "GitHub Releases update source saved"
        }
    }

    fun canRequestPackageInstalls(): Boolean = updateManager.canRequestPackageInstalls()

    fun buildUnknownSourcesSettingsIntent() = updateManager.buildUnknownSourcesSettingsIntent()

    fun buildInstallIntent(apkFilePath: String) = updateManager.buildInstallIntent(apkFilePath)

    fun buildBrowserReleaseIntent(releaseUrl: String) = updateManager.buildBrowserReleaseIntent(releaseUrl)

    fun saveBackendConfig(url: String, headerName: String, clientAlias: String) {
        viewModelScope.launch {
            repository.saveCustomBackendConfig(url, headerName, clientAlias)
            _snackbarMessage.value = "Secure backend configuration saved"
        }
    }

    fun testBackendConnection(url: String, headerName: String, clientAlias: String) {
        if (url.isBlank()) {
            _backendTestStatus.value = "Enter a secure HTTPS backend URL to test custom proxy discovery."
            return
        }
        viewModelScope.launch {
            _backendTestStatus.value = "Testing secure backend…"
            val res = repository.testCustomBackend(url, headerName, clientAlias)
            _backendTestStatus.value = res.fold(
                onSuccess = { it },
                onFailure = { "Connection failed: ${it.localizedMessage ?: "Check URL & TLS"}" }
            )
        }
    }

    fun importOnnxModel(uri: Uri) {
        viewModelScope.launch {
            val res = repository.importOnnxModelFromUri(uri)
            res.onSuccess { status ->
                _snackbarMessage.value = "Loaded ONNX model: ${status.modelDisplayName}"
            }.onFailure { err ->
                _snackbarMessage.value = "ONNX load failed: ${err.localizedMessage ?: "Invalid .onnx file"}"
            }
        }
    }

    fun resetOnnxModel() {
        viewModelScope.launch {
            repository.resetCustomOnnxModel()
            _snackbarMessage.value = "Restored built-in My AI Offline core"
        }
    }

    fun resetUsageMetrics() {
        viewModelScope.launch {
            repository.resetUsageLogs()
            _snackbarMessage.value = "Usage analytics cleared"
        }
    }

    private suspend fun logFailure(model: AiModelInfo, latencyMs: Long, category: String) {
        repository.logUsage(
            modelInfo = model,
            effectiveModelId = model.id,
            effectiveModelName = model.displayName,
            inputTokens = 0,
            outputTokens = 0,
            latencyMs = latencyMs,
            isSuccess = false,
            errorCategory = category
        )
    }

    private fun classifyError(e: Exception, model: AiModelInfo): Triple<String, String, Boolean> {
        val raw = e.localizedMessage.orEmpty()
        val lower = raw.lowercase()
        return when {
            e is QuotaExceededException || "429" in lower || "quota" in lower -> Triple(
                "Quota or rate limit reached for ${model.displayName}. ${if (model.requiresBilling) "Pro & Image models require Firebase Blaze billing. " else ""}Try Gemini 3.5 Flash-Lite or My AI Offline.",
                "QUOTA_EXCEEDED",
                false
            )
            "app check" in lower || "403" in lower -> Triple(
                "Firebase App Check attestation error (HTTP 403): $raw",
                "APP_CHECK_403",
                false
            )
            "not found" in lower || "404" in lower || "unsupported" in lower || "deprecated" in lower -> Triple(
                "${model.displayName} (${model.id}) is currently unavailable on this backend. Refresh the model list or switch models.",
                "UNSUPPORTED_MODEL",
                true
            )
            e is ServerException -> Triple(
                "Gemini backend error: ${raw.ifBlank { "Service temporarily unavailable." }}",
                "SERVER_ERROR",
                false
            )
            else -> Triple(
                raw.ifBlank { "Generation failed. Check connectivity or switch to My AI Offline." },
                "GENERAL_ERROR",
                false
            )
        }
    }

    override fun onCleared() {
        super.onCleared()
        activeDownloadJob?.cancel()
        networkMonitor.unregister()
        onnxEngine.closeSession()
    }
}
