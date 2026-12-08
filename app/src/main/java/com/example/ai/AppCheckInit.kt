package com.example.ai

import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory

private const val TAG = "AppCheckInit"

// App Check contract keys defined by the Firebase SDK and runtime harness.
private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"

data class AppCheckDiagnostic(
    val initialized: Boolean = false,
    val providerMode: String = "Not initialized",
    val projectId: String = "",
    val debugTokenPresent: Boolean = false,
    val lastError: String? = null
)

object AppCheckDiagnosticsStore {
    @Volatile
    var status: AppCheckDiagnostic = AppCheckDiagnostic()
        internal set
}

fun configureAppCheck(context: Context, intent: Intent?) {
    try {
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }
        val app = FirebaseApp.getInstance()
        val projectId = app.options.projectId.orEmpty()

        if (BuildConfig.DEBUG) {
            val debugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)
            if (!debugToken.isNullOrEmpty()) {
                val persistenceKey = app.persistenceKey
                val prefs = context.getSharedPreferences(
                    "$DEBUG_STORE_PREFIX$persistenceKey",
                    Context.MODE_PRIVATE
                )
                // Synchronous commit() is required before DebugAppCheckProviderFactory reads it.
                prefs.edit()
                    .putString(DEBUG_SECRET_KEY, debugToken)
                    .commit()
                Log.d(TAG, "App Check debug secret configured successfully.")
            } else {
                Log.w(TAG, "No debug token found in Intent extra.")
            }

            FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                DebugAppCheckProviderFactory.getInstance()
            )
            Log.d(TAG, "DebugAppCheckProviderFactory installed.")
            AppCheckDiagnosticsStore.status = AppCheckDiagnostic(
                initialized = true,
                providerMode = "Debug Attestation (Firebase AI Logic)",
                projectId = projectId,
                debugTokenPresent = !debugToken.isNullOrEmpty()
            )
        } else {
            val resId = context.resources.getIdentifier(
                RECAPTCHA_SITE_KEY_RES,
                "string",
                context.packageName
            )
            if (resId != 0) {
                val siteKey = context.getString(resId)
                if (siteKey.isNotBlank()) {
                    FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                        RecaptchaAppCheckProviderFactory.getInstance(siteKey)
                    )
                    Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
                    AppCheckDiagnosticsStore.status = AppCheckDiagnostic(
                        initialized = true,
                        providerMode = "reCAPTCHA Enterprise (Release)",
                        projectId = projectId
                    )
                } else {
                    Log.e(TAG, "recaptcha_site_key resource string is blank.")
                    AppCheckDiagnosticsStore.status = AppCheckDiagnostic(
                        initialized = false,
                        providerMode = "Missing reCAPTCHA key",
                        projectId = projectId,
                        lastError = "recaptcha_site_key resource string is blank."
                    )
                }
            } else {
                Log.e(TAG, "recaptcha_site_key string resource not found in package.")
                AppCheckDiagnosticsStore.status = AppCheckDiagnostic(
                    initialized = false,
                    providerMode = "Missing reCAPTCHA resource",
                    projectId = projectId,
                    lastError = "recaptcha_site_key string resource not found."
                )
            }
        }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to initialize Firebase App Check", e)
        AppCheckDiagnosticsStore.status = AppCheckDiagnostic(
            initialized = false,
            providerMode = "Initialization Error",
            lastError = e.localizedMessage ?: "Failed to initialize Firebase App Check"
        )
    }
}
