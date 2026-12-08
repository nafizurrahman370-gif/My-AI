package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.ai.configureAppCheck
import com.example.ui.MyAiApp
import com.example.update.UpdateNotificationHelper

class MainActivity : ComponentActivity() {
    private var openUpdatePromptTrigger by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure Firebase App Check with launch intent before any UI or Firebase calls.
        configureAppCheck(this, intent)

        // Ensure update notification channel exists on Android 8+.
        UpdateNotificationHelper.ensureChannel(this)
        openUpdatePromptTrigger = intent?.getBooleanExtra(
            UpdateNotificationHelper.EXTRA_OPEN_UPDATE_PROMPT,
            false
        ) == true

        // STEP 2: Enable edge-to-edge and mount Jetpack Compose UI.
        enableEdgeToEdge()
        setContent {
            MyAiApp(
                openUpdateFromNotification = openUpdatePromptTrigger,
                onConsumedUpdateNotificationTrigger = { openUpdatePromptTrigger = false }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(UpdateNotificationHelper.EXTRA_OPEN_UPDATE_PROMPT, false)) {
            openUpdatePromptTrigger = true
        }
    }
}
