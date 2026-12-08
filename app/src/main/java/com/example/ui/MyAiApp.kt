package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Chat
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.example.ui.screens.ChatScreen
import com.example.ui.screens.ModelsCatalogScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.UsageAnalyticsScreen
import com.example.ui.theme.MyAiTheme

enum class AppDestination(
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    CHAT(R.string.nav_chat, Icons.Filled.Chat, Icons.Outlined.Chat),
    MODELS(R.string.nav_models, Icons.Filled.AutoAwesome, Icons.Outlined.AutoAwesome),
    USAGE(R.string.nav_usage, Icons.Filled.Analytics, Icons.Outlined.Analytics),
    SETTINGS(R.string.nav_settings, Icons.Filled.Settings, Icons.Outlined.Settings)
}

@Composable
fun MyAiApp(viewModel: MyAiViewModel = viewModel()) {
    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val models by viewModel.models.collectAsStateWithLifecycle()
    val activeModel by viewModel.selectedModel.collectAsStateWithLifecycle()
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val activeConversationId by viewModel.activeConversationId.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val generationState by viewModel.generationState.collectAsStateWithLifecycle()
    val pendingAttachment by viewModel.pendingAttachment.collectAsStateWithLifecycle()
    val usageOverview by viewModel.usageOverview.collectAsStateWithLifecycle()
    val onnxStatus by viewModel.onnxStatus.collectAsStateWithLifecycle()
    val isOnline by viewModel.isOnline.collectAsStateWithLifecycle()
    val isRefreshingModels by viewModel.isRefreshingModels.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val backendTestStatus by viewModel.backendTestStatus.collectAsStateWithLifecycle()

    var currentDestination by rememberSaveable { mutableStateOf(AppDestination.CHAT) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(snackbarMessage) {
        val msg = snackbarMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearSnackbar()
        }
    }

    // Back gesture returns from secondary tabs cleanly to Chat
    BackHandler(enabled = currentDestination != AppDestination.CHAT) {
        currentDestination = AppDestination.CHAT
    }

    MyAiTheme(themePreference = preferences.themePreference) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useRail = maxWidth >= 600.dp

            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                bottomBar = {
                    if (!useRail) {
                        NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                            AppDestination.entries.forEach { dest ->
                                val selected = currentDestination == dest
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { currentDestination = dest },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                            contentDescription = stringResource(dest.labelRes)
                                        )
                                    },
                                    label = { Text(stringResource(dest.labelRes)) },
                                    modifier = Modifier.testTag("nav_${dest.name.lowercase()}")
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    if (useRail) {
                        NavigationRail(
                            containerColor = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.fillMaxHeight()
                        ) {
                            AppDestination.entries.forEach { dest ->
                                val selected = currentDestination == dest
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = { currentDestination = dest },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                            contentDescription = stringResource(dest.labelRes)
                                        )
                                    },
                                    label = { Text(stringResource(dest.labelRes)) },
                                    modifier = Modifier.testTag("rail_${dest.name.lowercase()}")
                                )
                            }
                        }
                    }

                    Box(modifier = Modifier.weight(1f)) {
                        when (currentDestination) {
                            AppDestination.CHAT -> ChatScreen(
                                models = models,
                                activeModel = activeModel,
                                defaultModelId = preferences.defaultModelId,
                                conversations = conversations,
                                activeConversationId = activeConversationId,
                                messages = messages,
                                generationState = generationState,
                                pendingAttachment = pendingAttachment,
                                isOnline = isOnline,
                                offlineOnlyMode = preferences.offlineOnlyMode,
                                isRefreshingModels = isRefreshingModels,
                                syncSource = preferences.lastModelSyncSource,
                                themePreference = preferences.themePreference,
                                onSelectModel = viewModel::selectModel,
                                onSetDefaultModel = viewModel::setDefaultModel,
                                onRefreshModels = { viewModel.refreshModels(silent = false) },
                                onSendMessage = viewModel::sendMessage,
                                onStopGeneration = viewModel::stopGeneration,
                                onRetryLast = viewModel::retryLastMessage,
                                onDismissError = viewModel::dismissError,
                                onAttachMedia = viewModel::attachMedia,
                                onClearAttachment = viewModel::clearAttachment,
                                onSwitchModelForAttachment = viewModel::switchToCompatibleModelForAttachment,
                                onNewConversation = viewModel::startNewConversation,
                                onSelectConversation = viewModel::selectConversation,
                                onDeleteConversation = viewModel::deleteConversation,
                                onToggleTheme = viewModel::toggleQuickTheme,
                                onCopyFeedback = viewModel::showNotice
                            )

                            AppDestination.MODELS -> ModelsCatalogScreen(
                                models = models,
                                selectedModelId = activeModel.id,
                                defaultModelId = preferences.defaultModelId,
                                isRefreshing = isRefreshingModels,
                                isOnline = isOnline,
                                offlineOnlyMode = preferences.offlineOnlyMode,
                                lastSyncAt = preferences.lastModelSyncAt,
                                syncSource = preferences.lastModelSyncSource,
                                onSelectAndChat = { modelId ->
                                    viewModel.selectModel(modelId)
                                    currentDestination = AppDestination.CHAT
                                },
                                onSetDefaultModel = viewModel::setDefaultModel,
                                onRefreshModels = { viewModel.refreshModels(silent = false) }
                            )

                            AppDestination.USAGE -> UsageAnalyticsScreen(
                                overview = usageOverview,
                                onResetUsage = viewModel::resetUsageMetrics
                            )

                            AppDestination.SETTINGS -> SettingsScreen(
                                preferences = preferences,
                                models = models,
                                onnxStatus = onnxStatus,
                                appCheckDiagnostic = viewModel.appCheckDiagnostic,
                                backendTestStatus = backendTestStatus,
                                onSetTheme = viewModel::setThemePreference,
                                onSetOfflineOnly = viewModel::setOfflineOnlyMode,
                                onOpenModelsCatalog = { currentDestination = AppDestination.MODELS },
                                onImportOnnxUri = viewModel::importOnnxModel,
                                onResetOnnxModel = viewModel::resetOnnxModel,
                                onSaveBackendConfig = viewModel::saveBackendConfig,
                                onTestBackend = viewModel::testBackendConnection
                            )
                        }
                    }
                }
            }
        }
    }
}
