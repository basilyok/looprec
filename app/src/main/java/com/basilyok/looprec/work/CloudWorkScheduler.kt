package com.basilyok.looprec.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.basilyok.looprec.data.LoopSettingsRepository
import com.basilyok.looprec.data.SecureCredentialsStore
import com.basilyok.looprec.model.LoopSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * Schedules strictly event-driven one-shot [WorkManager] jobs for post-save transcription
 * and two-way cloud sync. Intentionally schedules ZERO periodic background wakeups.
 */
class CloudWorkScheduler(
    private val context: Context,
    private val settingsRepository: LoopSettingsRepository,
    private val credentialsStore: SecureCredentialsStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun onClipSaved(clipId: String) {
        scope.launch {
            val settings = settingsRepository.settingsFlow.first()
            val hasKey = credentialsStore.getApiKey(settings.transcriptionProvider).isNotBlank()
            if (settings.transcriptionEnabled && settings.autoTranscribeOnSave && hasKey) {
                enqueueTranscription(clipId, settings)
            }
            if (settings.googleDriveSyncEnabled || settings.safSyncEnabled) {
                enqueuePushClip(clipId, settings)
            }
        }
    }

    fun enqueueTranscription(clipId: String, settingsOverride: LoopSettings? = null) {
        scope.launch {
            val settings = settingsOverride ?: settingsRepository.settingsFlow.first()
            val constraints = buildNetworkConstraints(settings, needsNetwork = true)
            val req = OneTimeWorkRequestBuilder<TranscribeClipWorker>()
                .setInputData(workDataOf(TranscribeClipWorker.KEY_CLIP_ID to clipId))
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag("transcribe")
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "transcribe_$clipId",
                ExistingWorkPolicy.REPLACE,
                req
            )
        }
    }

    fun enqueuePushClip(clipId: String, settingsOverride: LoopSettings? = null) {
        scope.launch {
            val settings = settingsOverride ?: settingsRepository.settingsFlow.first()
            if (!settings.googleDriveSyncEnabled && !settings.safSyncEnabled) return@launch
            val needsNetwork = settings.googleDriveSyncEnabled
            val req = OneTimeWorkRequestBuilder<SyncCloudWorker>()
                .setInputData(
                    workDataOf(
                        SyncCloudWorker.KEY_MODE to SyncCloudWorker.MODE_PUSH_CLIP,
                        SyncCloudWorker.KEY_CLIP_ID to clipId
                    )
                )
                .setConstraints(buildNetworkConstraints(settings, needsNetwork = needsNetwork))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag("sync")
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "sync_push_$clipId",
                ExistingWorkPolicy.REPLACE,
                req
            )
        }
    }

    fun enqueuePushSpeakers() {
        scope.launch {
            val settings = settingsRepository.settingsFlow.first()
            if (!settings.googleDriveSyncEnabled && !settings.safSyncEnabled) return@launch
            val needsNetwork = settings.googleDriveSyncEnabled
            val req = OneTimeWorkRequestBuilder<SyncCloudWorker>()
                .setInputData(workDataOf(SyncCloudWorker.KEY_MODE to SyncCloudWorker.MODE_PUSH_SPEAKERS))
                .setConstraints(buildNetworkConstraints(settings, needsNetwork = needsNetwork))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag("sync")
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "sync_push_speakers",
                ExistingWorkPolicy.REPLACE,
                req
            )
        }
    }

    fun enqueuePullAll(expeditedIfPossible: Boolean = false) {
        scope.launch {
            val settings = settingsRepository.settingsFlow.first()
            if (!settings.googleDriveSyncEnabled && !settings.safSyncEnabled) return@launch
            val needsNetwork = settings.googleDriveSyncEnabled
            val constraints = if (expeditedIfPossible && needsNetwork) {
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            } else {
                buildNetworkConstraints(settings, needsNetwork = needsNetwork)
            }
            val req = OneTimeWorkRequestBuilder<SyncCloudWorker>()
                .setInputData(workDataOf(SyncCloudWorker.KEY_MODE to SyncCloudWorker.MODE_SYNC_ALL))
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag("sync")
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "sync_all",
                ExistingWorkPolicy.KEEP,
                req
            )
        }
    }

    private fun buildNetworkConstraints(settings: LoopSettings, needsNetwork: Boolean): Constraints {
        val builder = Constraints.Builder()
        if (needsNetwork) {
            val netType = if (settings.wifiOnlyCloudJobs) {
                NetworkType.UNMETERED
            } else {
                NetworkType.CONNECTED
            }
            builder.setRequiredNetworkType(netType)
        }
        if (settings.requireChargingForCloudJobs) {
            builder.setRequiresCharging(true)
        }
        return builder.build()
    }
}
