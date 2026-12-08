package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.AiModelInfo
import com.example.model.ChatMessage
import com.example.model.ConversationSummary
import com.example.model.MediaAttachment
import com.example.model.MediaKind
import com.example.model.MessageRole
import com.example.model.OFFLINE_ONNX_MODEL_ID
import com.example.model.ThemePreference
import com.example.ui.GenerationUiState
import com.example.ui.components.ChatComposerBar
import com.example.ui.components.ChatEmptyState
import com.example.ui.components.ChatMessageBubble
import com.example.ui.components.ModelSelectorSheet
import com.example.ui.components.ThinkingLoadingBubble
import com.example.ui.components.UpdateAvailableBanner
import com.example.ui.theme.StatusOfflineAmber
import com.example.ui.theme.StatusOnlineGreen
import com.example.update.AppReleaseInfo
import kotlinx.coroutines.launch

@Composable
fun ChatScreen(
    models: List<AiModelInfo>,
    activeModel: AiModelInfo,
    defaultModelId: String,
    conversations: List<ConversationSummary>,
    activeConversationId: Long?,
    messages: List<ChatMessage>,
    generationState: GenerationUiState,
    pendingAttachment: MediaAttachment?,
    isOnline: Boolean,
    offlineOnlyMode: Boolean,
    isRefreshingModels: Boolean,
    syncSource: String,
    themePreference: ThemePreference,
    availableUpdateRelease: AppReleaseInfo?,
    onReviewUpdate: () -> Unit,
    onSelectModel: (String) -> Unit,
    onSetDefaultModel: (String) -> Unit,
    onRefreshModels: () -> Unit,
    onSendMessage: (String) -> Unit,
    onStopGeneration: () -> Unit,
    onRetryLast: () -> Unit,
    onDismissError: () -> Unit,
    onAttachMedia: (android.net.Uri, MediaKind) -> Unit,
    onClearAttachment: () -> Unit,
    onSwitchModelForAttachment: (MediaKind) -> Unit,
    onNewConversation: () -> Unit,
    onSelectConversation: (Long) -> Unit,
    onDeleteConversation: (Long) -> Unit,
    onToggleTheme: () -> Unit,
    onCopyFeedback: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var promptText by rememberSaveable { mutableStateOf("") }
    var showModelSelector by remember { mutableStateOf(false) }

    // Zero-permission Android Photo Picker for Images and Videos (Play Policy compliant)
    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) onAttachMedia(uri, MediaKind.IMAGE)
    }

    val videoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) onAttachMedia(uri, MediaKind.VIDEO)
    }

    // Zero-permission SAF document picker for Audio files
    val audioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onAttachMedia(uri, MediaKind.AUDIO)
    }

    LaunchedEffect(messages.size, generationState) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size)
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        modifier = modifier,
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = MaterialTheme.colorScheme.surface
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp, vertical = 16.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.history_title),
                            style = MaterialTheme.typography.titleLarge
                        )
                        Button(
                            onClick = {
                                onNewConversation()
                                scope.launch { drawerState.close() }
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("drawer_new_chat_button")
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(R.string.new_chat))
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    HorizontalDivider()
                    Spacer(modifier = Modifier.height(8.dp))

                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        items(conversations, key = { it.id }) { conv ->
                            NavigationDrawerItem(
                                selected = conv.id == activeConversationId,
                                onClick = {
                                    onSelectConversation(conv.id)
                                    scope.launch { drawerState.close() }
                                },
                                icon = {
                                    Icon(
                                        imageVector = Icons.Default.ChatBubbleOutline,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                label = {
                                    Column {
                                        Text(
                                            text = conv.title,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                        Text(
                                            text = "${conv.messageCount} msgs • ${conv.lastModelId}",
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                },
                                badge = {
                                    IconButton(
                                        onClick = { onDeleteConversation(conv.id) },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.DeleteOutline,
                                            contentDescription = "Delete conversation",
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .statusBarsPadding()
                .imePadding()
        ) {
            // Top Chat Header with integrated Gemini Model Selector Pill
            ChatTopBar(
                activeModel = activeModel,
                isOnline = isOnline,
                offlineOnlyMode = offlineOnlyMode,
                themePreference = themePreference,
                onOpenDrawer = { scope.launch { drawerState.open() } },
                onOpenModelSelector = { showModelSelector = true },
                onToggleTheme = onToggleTheme,
                onNewChat = onNewConversation
            )

            // Non-intrusive update banner when a newer verified GitHub Release is available
            AnimatedVisibility(visible = availableUpdateRelease != null) {
                availableUpdateRelease?.let { rel ->
                    UpdateAvailableBanner(
                        release = rel,
                        onReviewUpdate = onReviewUpdate
                    )
                }
            }

            // Offline status bar when network is lost and user is on a cloud model
            AnimatedVisibility(visible = (!isOnline || offlineOnlyMode) && !activeModel.isOffline) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CloudOff,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (offlineOnlyMode) {
                                    "Offline-Only Mode is active."
                                } else {
                                    "No internet connection."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                        TextButton(
                            onClick = { onSelectModel(OFFLINE_ONNX_MODEL_ID) },
                            modifier = Modifier.testTag("banner_switch_offline_button")
                        ) {
                            Text("Use My AI Offline")
                        }
                    }
                }
            }

            // Messages list or Empty State
            Box(modifier = Modifier.weight(1f)) {
                if (messages.isEmpty() && generationState is GenerationUiState.Idle) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 16.dp)
                    ) {
                        item {
                            ChatEmptyState(
                                activeModel = activeModel,
                                isOnline = isOnline,
                                onSelectPrompt = { prompt ->
                                    promptText = ""
                                    onSendMessage(prompt)
                                },
                                onOpenModelSelector = { showModelSelector = true }
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(messages, key = { it.id }) { msg ->
                            ChatMessageBubble(
                                message = msg,
                                onCopyText = onCopyFeedback
                            )
                        }

                        item(key = "active_generation_item") {
                            when (val state = generationState) {
                                is GenerationUiState.Loading -> {
                                    ThinkingLoadingBubble(
                                        modelName = state.modelName,
                                        isImageGen = state.isImageGen,
                                        isAudioGen = state.isAudioGen,
                                        elapsedSeconds = state.elapsedSeconds
                                    )
                                }
                                is GenerationUiState.Streaming -> {
                                    ChatMessageBubble(
                                        message = ChatMessage(
                                            id = -1L,
                                            conversationId = activeConversationId ?: 0L,
                                            role = MessageRole.ASSISTANT,
                                            text = state.partialText,
                                            modelId = activeModel.id,
                                            modelName = state.modelName
                                        ),
                                        onCopyText = onCopyFeedback
                                    )
                                }
                                is GenerationUiState.Error -> {
                                    ChatErrorCard(
                                        message = state.message,
                                        canSwitchOffline = state.canSwitchOffline,
                                        isUnsupportedModel = state.isUnsupportedModel,
                                        onRetry = onRetryLast,
                                        onSwitchOffline = {
                                            onDismissError()
                                            onSelectModel(OFFLINE_ONNX_MODEL_ID)
                                        },
                                        onOpenModels = {
                                            onDismissError()
                                            showModelSelector = true
                                        }
                                    )
                                }
                                GenerationUiState.Idle -> Unit
                            }
                        }
                    }
                }
            }

            // Bottom Composer Bar
            ChatComposerBar(
                text = promptText,
                onTextChange = { promptText = it },
                activeModel = activeModel,
                isGenerating = generationState is GenerationUiState.Loading ||
                    generationState is GenerationUiState.Streaming,
                pendingAttachment = pendingAttachment,
                onClearAttachment = onClearAttachment,
                onSwitchModelForAttachment = onSwitchModelForAttachment,
                onPickImage = {
                    imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
                onPickVideo = {
                    videoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                },
                onPickAudio = {
                    audioPicker.launch(arrayOf("audio/*"))
                },
                onSend = {
                    val toSend = promptText
                    promptText = ""
                    onSendMessage(toSend)
                },
                onStop = onStopGeneration
            )
        }
    }

    if (showModelSelector) {
        ModelSelectorSheet(
            models = models,
            selectedModelId = activeModel.id,
            defaultModelId = defaultModelId,
            isRefreshing = isRefreshingModels,
            isOnline = isOnline,
            offlineOnlyMode = offlineOnlyMode,
            syncSource = syncSource,
            onSelectModel = onSelectModel,
            onSetDefaultModel = onSetDefaultModel,
            onRefreshModels = onRefreshModels,
            onDismiss = { showModelSelector = false }
        )
    }
}

@Composable
private fun ChatTopBar(
    activeModel: AiModelInfo,
    isOnline: Boolean,
    offlineOnlyMode: Boolean,
    themePreference: ThemePreference,
    onOpenDrawer: () -> Unit,
    onOpenModelSelector: () -> Unit,
    onToggleTheme: () -> Unit,
    onNewChat: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onOpenDrawer,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("open_history_drawer_button")
            ) {
                Icon(Icons.Default.Menu, contentDescription = stringResource(R.string.history_title))
            }

            // Prominent interactive Model Selector Pill inside the Chat Screen
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp)
                    .testTag("chat_model_selector_button")
                    .clickable(onClick = onOpenModelSelector),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(
                    1.dp,
                    if (activeModel.isOffline) {
                        MaterialTheme.colorScheme.secondary.copy(alpha = 0.6f)
                    } else {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                    }
                )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (activeModel.isOffline) Icons.Default.Memory else Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = if (activeModel.isOffline) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = activeModel.displayName,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            activeModel.isOffline -> StatusOfflineAmber
                                            isOnline && !offlineOnlyMode -> StatusOnlineGreen
                                            else -> MaterialTheme.colorScheme.error
                                        }
                                    )
                            )
                            Text(
                                text = if (activeModel.isOffline) {
                                    "On-Device ONNX"
                                } else {
                                    "${activeModel.tier.badge} • ${activeModel.capabilities.take(2).joinToString("/") { it.shortLabel }}"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.select_model),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            IconButton(
                onClick = onToggleTheme,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("quick_theme_toggle_button")
            ) {
                Icon(
                    imageVector = if (themePreference == ThemePreference.DARK) {
                        Icons.Default.LightMode
                    } else {
                        Icons.Default.DarkMode
                    },
                    contentDescription = stringResource(R.string.toggle_theme)
                )
            }

            IconButton(
                onClick = onNewChat,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("new_chat_button")
            ) {
                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.new_chat))
            }
        }
    }
}

@Composable
private fun ChatErrorCard(
    message: String,
    canSwitchOffline: Boolean,
    isUnsupportedModel: Boolean,
    onRetry: () -> Unit,
    onSwitchOffline: () -> Unit,
    onOpenModels: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .testTag("chat_error_card"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.ErrorOutline,
                    contentDescription = "Error",
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onRetry,
                    modifier = Modifier.testTag("error_retry_button")
                ) {
                    Text(stringResource(R.string.retry_action))
                }
                if (canSwitchOffline) {
                    Button(
                        onClick = onSwitchOffline,
                        modifier = Modifier.testTag("error_switch_offline_button")
                    ) {
                        Text("My AI Offline")
                    }
                } else if (isUnsupportedModel) {
                    Button(onClick = onOpenModels) {
                        Text("Switch Model")
                    }
                }
            }
        }
    }
}
