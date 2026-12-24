package com.basilyok.looprec.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.basilyok.looprec.LoopRecApplication
import com.basilyok.looprec.sync.DriveAuthRequiredException

class SyncCloudWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as LoopRecApplication
        val mode = inputData.getString(KEY_MODE) ?: MODE_SYNC_ALL
        val clipId = inputData.getString(KEY_CLIP_ID)

        val outcome = when (mode) {
            MODE_PUSH_CLIP -> {
                if (clipId.isNullOrBlank()) return Result.success()
                app.syncEngine.pushClip(clipId)
            }
            MODE_PUSH_SPEAKERS -> app.syncEngine.pushKnownSpeakers()
            else -> app.syncEngine.syncAll()
        }

        return outcome.fold(
            onSuccess = { Result.success() },
            onFailure = { err ->
                if (err is DriveAuthRequiredException || err.message?.contains("expired", ignoreCase = true) == true) {
                    Result.failure()
                } else if (runAttemptCount < 3) {
                    Result.retry()
                } else {
                    Result.failure()
                }
            }
        )
    }

    companion object {
        const val KEY_MODE = "sync_mode"
        const val KEY_CLIP_ID = "clip_id"
        const val MODE_PUSH_CLIP = "push_clip"
        const val MODE_PUSH_SPEAKERS = "push_speakers"
        const val MODE_SYNC_ALL = "sync_all"
    }
}
