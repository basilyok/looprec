package com.basilyok.looprec.tasker

import kotlinx.coroutines.CompletableDeferred
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class TaskerClipInfo(
    val id: String,
    val displayName: String,
    val filePath: String,
    val durationMs: Long
)

data class TaskerCommandResult(
    val success: Boolean,
    val status: String,
    val isRecording: Boolean,
    val isExtendedCapture: Boolean = false,
    val clip: TaskerClipInfo? = null,
    val errorMessage: String? = null,
    val backgroundStartBlocked: Boolean = false,
    val bufferedDurationMs: Long? = null
)

/**
 * In-process correlation bus connecting Tasker broadcasts/trampoline activities to
 * [com.basilyok.looprec.service.LoopRecordingService] completion results.
 */
object TaskerCommandBus {

    private val pending = ConcurrentHashMap<String, CompletableDeferred<TaskerCommandResult>>()

    fun register(): Pair<String, CompletableDeferred<TaskerCommandResult>> {
        val requestId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<TaskerCommandResult>()
        pending[requestId] = deferred
        return requestId to deferred
    }

    /**
     * Awaits the result for [requestId] without removing it, allowing both the trampoline
     * activity and the calling dispatcher to observe the same completion.
     */
    suspend fun awaitIfPending(requestId: String?): TaskerCommandResult? {
        if (requestId.isNullOrBlank()) return null
        val deferred = pending[requestId] ?: return null
        return deferred.await()
    }

    fun complete(requestId: String?, result: TaskerCommandResult) {
        if (requestId.isNullOrBlank()) return
        pending[requestId]?.complete(result)
    }

    fun remove(requestId: String?) {
        if (requestId.isNullOrBlank()) return
        val removed = pending.remove(requestId)
        if (removed != null && removed.isActive) {
            removed.cancel()
        }
    }
}
