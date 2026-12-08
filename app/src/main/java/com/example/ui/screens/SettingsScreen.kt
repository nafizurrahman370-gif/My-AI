package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ai.AppCheckDiagnostic
import com.example.model.AiModelInfo
import com.example.model.OnnxEngineStatus
import com.example.model.ThemePreference
import com.example.model.UserPreferences
import com.example.ui.components.UpdateSettingsCard
import com.example.update.AppReleaseInfo
import com.example.update.InstalledAppVersion
import com.example.update.UpdateUiState
import java.util.Locale

@Composable
fun SettingsScreen(
    preferences: UserPreferences,
    models: List<AiModelInfo>,
    onnxStatus: OnnxEngineStatus,
    appCheckDiagnostic: AppCheckDiagnostic,
    backendTestStatus: String?,
    installedVersion: InstalledAppVersion,
    updateUiState: UpdateUiState,
    releaseHistory: List<AppReleaseInfo>,
    isLoadingReleaseHistory: Boolean,
    onSetTheme: (ThemePreference) -> Unit,
    onSetOfflineOnly: (Boolean) -> Unit,
    onOpenModelsCatalog: () -> Unit,
    onImportOnnxUri: (Uri) -> Unit,
    onResetOnnxModel: () -> Unit,
    onSaveBackendConfig: (String, String, String) -> Unit,
    onTestBackend: (String, String, String) -> Unit,
    onToggleAutoUpdate: (Boolean) -> Unit,
    onSaveUpdateRepoConfig: (String, String) -> Unit,
    onCheckUpdatesNow: () -> Unit,
    onLoadReleaseHistory: () -> Unit,
    onDownloadRelease: (AppReleaseInfo) -> Unit,
    onCopyNotice: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var backendUrl by remember(preferences.customBackendUrl) {
        mutableStateOf(preferences.customBackendUrl)
    }
    var authHeaderName by remember(preferences.backendAuthHeaderName) {
        mutableStateOf(preferences.backendAuthHeaderName)
    }
    var clientAlias by remember(preferences.backendClientAlias) {
        mutableStateOf(preferences.backendClientAlias)
    }

    val defaultModelName = remember(models, preferences.defaultModelId) {
        models.firstOrNull { it.id == preferences.defaultModelId }?.displayName ?: preferences.defaultModelId
    }

    // Zero-permission SAF document picker for importing user's .onnx model
    val onnxPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onImportOnnxUri(uri)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Text(
                    text = "Settings & Backend",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "Configure appearance, offline ONNX weights, and zero-key backend security",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // 1. Appearance (Light / Dark / System)
            item {
                SettingsCard(
                    title = "Appearance",
                    subtitle = "Switch between Dark Mode, Light Mode, or System default",
                    icon = Icons.Default.Palette
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ThemePreference.entries.forEach { option ->
                            FilterChip(
                                selected = preferences.themePreference == option,
                                onClick = { onSetTheme(option) },
                                label = { Text(option.label) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("theme_option_${option.name.lowercase()}")
                            )
                        }
                    }
                }
            }

            // 2. Default Model & Offline-Only Toggle
            item {
                SettingsCard(
                    title = "Model Defaults & Offline Mode",
                    subtitle = "Keep Gemini cloud models optional so My AI Offline works anytime",
                    icon = Icons.Default.CloudOff
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Default Model",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = defaultModelName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        FilledTonalButton(onClick = onOpenModelsCatalog) {
                            Icon(Icons.Default.Star, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Change")
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Offline-Only Mode",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "Disable cloud Gemini API calls and route all chats to My AI Offline.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Switch(
                            checked = preferences.offlineOnlyMode,
                            onCheckedChange = onSetOfflineOnly,
                            modifier = Modifier.testTag("offline_only_switch")
                        )
                    }
                }
            }

            // 3. My AI Offline (ONNX Model)
            item {
                SettingsCard(
                    title = stringResource(R.string.onnx_section_title),
                    subtitle = "Run your independently trained .onnx model locally via ONNX Runtime",
                    icon = Icons.Default.Memory
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = onnxStatus.modelDisplayName,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = onnxStatus.runtimeVersion,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (onnxStatus.isCustomModelLoaded) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "Size: ${formatMb(onnxStatus.fileSizeBytes)} • Inputs: ${onnxStatus.inputNames.joinToString()} • Outputs: ${onnxStatus.outputNames.joinToString()}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (!onnxStatus.loadError.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "Error: ${onnxStatus.loadError}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { onnxPicker.launch(arrayOf("*/*")) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("import_onnx_button")
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.import_onnx_button))
                        }
                        if (onnxStatus.isCustomModelLoaded) {
                            OutlinedButton(
                                onClick = onResetOnnxModel,
                                modifier = Modifier.testTag("reset_onnx_button")
                            ) {
                                Text(stringResource(R.string.reset_onnx_button))
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Tip: You can also bundle your weights directly at app/src/main/assets/my_ai_model.onnx before building.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // 4. Secure Backend & API Configuration (Zero-Key APK Architecture)
            item {
                SettingsCard(
                    title = stringResource(R.string.secure_backend_title),
                    subtitle = "Gemini API keys are NEVER embedded in the Android APK",
                    icon = Icons.Default.Security
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.VerifiedUser,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Firebase AI Logic + App Check Active",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Provider: ${appCheckDiagnostic.providerMode}\n" +
                                    "Firebase Project: ${appCheckDiagnostic.projectId.ifBlank { "Configured via google-services.json" }}\n" +
                                    "Embedded Gemini API Key in APK: None (Zero-Key Backend)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (!appCheckDiagnostic.lastError.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "App Check Warning: ${appCheckDiagnostic.lastError}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Optional Custom Secure Model-Listing Backend",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = "Point to your own HTTPS backend proxy (e.g., Cloud Run / Firebase Functions) that holds your Gemini API key server-side and exposes GET /v1beta/models.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedTextField(
                        value = backendUrl,
                        onValueChange = { backendUrl = it },
                        label = { Text("HTTPS Backend Proxy URL (optional)") },
                        placeholder = { Text("https://api.your-backend.example.com") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("backend_url_input")
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = authHeaderName,
                            onValueChange = { authHeaderName = it },
                            label = { Text("Client Header") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = clientAlias,
                            onValueChange = { clientAlias = it },
                            label = { Text("App Token / Alias") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    if (!backendTestStatus.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = backendTestStatus,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onSaveBackendConfig(backendUrl, authHeaderName, clientAlias) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("save_backend_config_button")
                        ) {
                            Text("Save Config")
                        }
                        OutlinedButton(
                            onClick = { onTestBackend(backendUrl, authHeaderName, clientAlias) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("test_backend_button")
                        ) {
                            Text("Test Endpoint")
                        }
                    }
                }
            }

            // 5. Automatic App Updates (GitHub Releases)
            item {
                UpdateSettingsCard(
                    preferences = preferences,
                    installedVersion = installedVersion,
                    updateUiState = updateUiState,
                    releaseHistory = releaseHistory,
                    isLoadingHistory = isLoadingReleaseHistory,
                    onToggleAutoUpdate = onToggleAutoUpdate,
                    onSaveRepoConfig = onSaveUpdateRepoConfig,
                    onCheckNow = onCheckUpdatesNow,
                    onLoadHistory = onLoadReleaseHistory,
                    onDownloadRelease = onDownloadRelease,
                    onCopyNotice = onCopyNotice
                )
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
                Column {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
            content()
        }
    }
}

private fun formatMb(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb < 1.0) "${bytes / 1024} KB" else String.format(Locale.US, "%.2f MB", mb)
}
