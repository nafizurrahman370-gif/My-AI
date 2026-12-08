package com.example.update

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.data.local.UserPreferencesRepository
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

private const val TAG = "UpdateCheckWorker"
private const val UNIQUE_WORK_NAME = "my_ai_periodic_update_check"

/**
 * Periodically checks official GitHub Releases in the background when network is
 * available and battery is not low, respecting the user's auto-update preference
 * and "Remind Me Later" snooze window.
 */
class UpdateCheckWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            val prefsRepo = UserPreferencesRepository(applicationContext)
            val prefs = prefsRepo.preferencesFlow.first()

            if (!prefs.autoUpdateEnabled || prefs.offlineOnlyMode) {
                return Result.success()
            }
            if (!GitHubReleasesClient.isValidRepoSlug(prefs.githubReleasesRepo)) {
                return Result.success()
            }

            val client = GitHubReleasesClient()
            val verifier = ApkSecurityVerifier(applicationContext)
            val installed = verifier.getInstalledVersionInfo()

            val releaseResult = client.fetchLatestRelease(prefs.githubReleasesRepo)
            prefsRepo.recordUpdateCheck(System.currentTimeMillis())

            releaseResult.onSuccess { latest ->
                val hasUpdate = VersionComparator.isUpdateAvailable(installed, latest)
                val now = System.currentTimeMillis()
                val isSnoozedForSameTag = prefs.remindLaterVersionTag == latest.tagName &&
                    now < prefs.remindLaterUntilMs

                if (hasUpdate && !isSnoozedForSameTag) {
                    UpdateNotificationHelper.showUpdateAvailableNotification(
                        context = applicationContext,
                        release = latest
                    )
                }
            }
            Result.success()
        } catch (e: Exception) {
            Log.w(TAG, "Periodic update check failed; will retry later", e)
            Result.retry()
        }
    }

    companion object {
        fun syncPeriodicSchedule(context: Context, enabled: Boolean) {
            val workManager = WorkManager.getInstance(context)
            if (!enabled) {
                workManager.cancelUniqueWork(UNIQUE_WORK_NAME)
                return
            }

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()

            val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(
                repeatInterval = 12,
                repeatIntervalTimeUnit = TimeUnit.HOURS
            )
                .setConstraints(constraints)
                .build()

            workManager.enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
