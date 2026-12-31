package com.basilyok.looprec.tasker

import com.basilyok.looprec.data.SavedClipsRepository
import com.basilyok.looprec.model.ClipTranscript
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class TaskerPluginProtocolTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = createTempDirectory("looprec_tasker_test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `fromIdOrAlias resolves IDs, enum names, UI titles, and natural phrases case-insensitively`() {
        assertEquals(TaskerControlAction.START_RECORDING, TaskerControlAction.fromIdOrAlias("start_recording"))
        assertEquals(TaskerControlAction.START_RECORDING, TaskerControlAction.fromIdOrAlias("  START  "))
        assertEquals(TaskerControlAction.START_RECORDING, TaskerControlAction.fromIdOrAlias("record"))
        assertEquals(TaskerControlAction.START_RECORDING, TaskerControlAction.fromIdOrAlias("Start Loop Recording"))

        assertEquals(TaskerControlAction.SAVE_LOOP, TaskerControlAction.fromIdOrAlias("save_loop"))
        assertEquals(TaskerControlAction.SAVE_LOOP, TaskerControlAction.fromIdOrAlias("save"))
        assertEquals(TaskerControlAction.SAVE_LOOP, TaskerControlAction.fromIdOrAlias("save_buffered"))
        assertEquals(TaskerControlAction.SAVE_LOOP, TaskerControlAction.fromIdOrAlias("Save buffered"))
        assertEquals(TaskerControlAction.SAVE_LOOP, TaskerControlAction.fromIdOrAlias("save_last"))

        assertEquals(TaskerControlAction.SAVE_AND_CONTINUE, TaskerControlAction.fromIdOrAlias("save_and_continue"))
        assertEquals(TaskerControlAction.SAVE_AND_CONTINUE, TaskerControlAction.fromIdOrAlias("save_continue"))
        assertEquals(TaskerControlAction.SAVE_AND_CONTINUE, TaskerControlAction.fromIdOrAlias("save_and_keep_recording"))
        assertEquals(
            TaskerControlAction.SAVE_AND_CONTINUE,
            TaskerControlAction.fromIdOrAlias("Save buffered and keep recording")
        )
        assertEquals(
            TaskerControlAction.SAVE_AND_CONTINUE,
            TaskerControlAction.fromIdOrAlias("Save Buffered & Keep Recording")
        )
        assertEquals(TaskerControlAction.SAVE_AND_CONTINUE, TaskerControlAction.fromIdOrAlias("extend"))

        assertEquals(TaskerControlAction.FINISH_CLIP, TaskerControlAction.fromIdOrAlias("finish_clip"))
        assertEquals(TaskerControlAction.FINISH_CLIP, TaskerControlAction.fromIdOrAlias("finish"))
        assertEquals(TaskerControlAction.FINISH_CLIP, TaskerControlAction.fromIdOrAlias("Finish & Save Clip"))

        assertEquals(TaskerControlAction.DISCARD_CLIP, TaskerControlAction.fromIdOrAlias("discard_clip"))
        assertEquals(TaskerControlAction.DISCARD_CLIP, TaskerControlAction.fromIdOrAlias("Discard Clip"))
        assertEquals(TaskerControlAction.DISCARD_CLIP, TaskerControlAction.fromIdOrAlias("cancel_clip"))

        assertEquals(TaskerControlAction.RESET_LOOP, TaskerControlAction.fromIdOrAlias("reset_loop"))
        assertEquals(TaskerControlAction.RESET_LOOP, TaskerControlAction.fromIdOrAlias("RESET"))
        assertEquals(TaskerControlAction.RESET_LOOP, TaskerControlAction.fromIdOrAlias("reset loop"))
        assertEquals(TaskerControlAction.RESET_LOOP, TaskerControlAction.fromIdOrAlias("clear_buffer"))

        assertEquals(TaskerControlAction.STOP_RECORDING, TaskerControlAction.fromIdOrAlias("stop_recording"))
        assertEquals(TaskerControlAction.STOP_RECORDING, TaskerControlAction.fromIdOrAlias("stop"))
        assertEquals(TaskerControlAction.STOP_RECORDING, TaskerControlAction.fromIdOrAlias("Stop Recording"))

        assertNull(TaskerControlAction.fromIdOrAlias(null))
        assertNull(TaskerControlAction.fromIdOrAlias(""))
        assertNull(TaskerControlAction.fromIdOrAlias("   "))
        assertNull(TaskerControlAction.fromIdOrAlias("nonexistent_command"))
    }

    @Test
    fun `direct broadcast and shortcut intent actions map without configuration bundles`() {
        TaskerControlAction.entries.forEach { action ->
            val shortcutAction = TaskerProtocol.shortcutIntentAction(action)
            assertEquals(action.id, TaskerProtocol.actionIdFromIntentAction(shortcutAction))
            assertTrue(TaskerProtocol.isSupportedReceiverIntentAction(shortcutAction))
        }

        assertEquals("start_recording", TaskerProtocol.actionIdFromIntentAction("com.basilyok.looprec.action.START"))
        assertEquals("save_loop", TaskerProtocol.actionIdFromIntentAction("com.basilyok.looprec.action.SAVE_LOOP"))
        assertEquals(
            "save_and_continue",
            TaskerProtocol.actionIdFromIntentAction("com.basilyok.looprec.action.SAVE_AND_CONTINUE")
        )
        assertEquals("finish_clip", TaskerProtocol.actionIdFromIntentAction("com.basilyok.looprec.action.FINISH_CLIP"))
        assertEquals("discard_clip", TaskerProtocol.actionIdFromIntentAction("com.basilyok.looprec.action.DISCARD_CLIP"))
        assertEquals("reset_loop", TaskerProtocol.actionIdFromIntentAction("com.basilyok.looprec.action.CLEAR_BUFFER"))
        assertEquals("reset_loop", TaskerProtocol.actionIdFromIntentAction("com.basilyok.looprec.action.RESET_LOOP"))
        assertEquals("stop_recording", TaskerProtocol.actionIdFromIntentAction("com.basilyok.looprec.action.STOP"))

        assertTrue(TaskerProtocol.isSupportedReceiverIntentAction(TaskerProtocol.ACTION_FIRE_SETTING))
        assertTrue(TaskerProtocol.isSupportedReceiverIntentAction("com.basilyok.looprec.action.SAVE_LOOP"))
        assertFalse(TaskerProtocol.isSupportedReceiverIntentAction("android.intent.action.BOOT_COMPLETED"))
        assertFalse(TaskerProtocol.isSupportedReceiverIntentAction(null))

        // Zero-extra direct broadcast falls back cleanly to intent.action
        val zeroExtraResolved = TaskerProtocol.resolveActionConfig(
            bundleAction = null,
            extraKeyAction = null,
            extraShortAction = null,
            intentAction = "com.basilyok.looprec.action.SAVE_AND_CONTINUE",
            bundleTitle = null,
            extraKeyTitle = null,
            extraShortTitle = null
        )
        assertEquals("save_and_continue" to null, zeroExtraResolved)

        // Explicit bundle / extra overrides direct intent action when present
        val overriddenResolved = TaskerProtocol.resolveActionConfig(
            bundleAction = "save_loop",
            extraKeyAction = "stop",
            extraShortAction = null,
            intentAction = TaskerProtocol.ACTION_FIRE_SETTING,
            bundleTitle = null,
            extraKeyTitle = null,
            extraShortTitle = "Quick Memo"
        )
        assertEquals("save_loop" to "Quick Memo", overriddenResolved)
    }

    @Test
    fun `relevantVariablesFor returns lowercase entries and includes clip vars for clip actions`() {
        val varRegex = Regex("^%[a-z0-9_]+\n.+\n.+$")

        val startVars = TaskerProtocol.relevantVariablesFor(TaskerControlAction.START_RECORDING)
        assertTrue(startVars.all { varRegex.matches(it) })
        assertTrue(startVars.any { it.startsWith("${TaskerProtocol.VAR_STATUS}\n") })
        assertFalse(startVars.any { it.startsWith("${TaskerProtocol.VAR_CLIP_ID}\n") })

        val saveVars = TaskerProtocol.relevantVariablesFor(TaskerControlAction.SAVE_LOOP)
        assertTrue(saveVars.all { varRegex.matches(it) })
        assertTrue(saveVars.any { it.startsWith("${TaskerProtocol.VAR_CLIP_ID}\n") })
        assertTrue(saveVars.any { it.startsWith("${TaskerProtocol.VAR_CLIP_PATH}\n") })

        val finishVars = TaskerProtocol.relevantVariablesFor(TaskerControlAction.FINISH_CLIP)
        assertTrue(finishVars.any { it.startsWith("${TaskerProtocol.VAR_CLIP_DURATION_MS}\n") })

        val stopVars = TaskerProtocol.relevantVariablesFor(TaskerControlAction.STOP_RECORDING)
        assertTrue(stopVars.any { it.startsWith("${TaskerProtocol.VAR_CLIP_NAME}\n") })

        val dynamicVars = TaskerProtocol.relevantVariablesFor(null)
        assertTrue(dynamicVars.all { varRegex.matches(it) })
        assertEquals(7, dynamicVars.size)
    }

    @Test
    fun `buildResultMap formats success without clip, success with clip, and error results`() {
        val startOk = TaskerProtocol.buildResultMap(
            TaskerCommandResult(
                success = true,
                status = "recording_started",
                isRecording = true,
                isExtendedCapture = false
            )
        )
        assertEquals("recording_started", startOk[TaskerProtocol.VAR_STATUS])
        assertEquals("true", startOk[TaskerProtocol.VAR_IS_RECORDING])
        assertEquals("false", startOk[TaskerProtocol.VAR_IS_EXTENDED])
        assertFalse(startOk.containsKey(TaskerProtocol.VAR_CLIP_ID))
        assertFalse(startOk.containsKey(TaskerProtocol.VAR_ERR_MSG))

        val saveOk = TaskerProtocol.buildResultMap(
            TaskerCommandResult(
                success = true,
                status = "loop_saved",
                isRecording = true,
                isExtendedCapture = false,
                clip = TaskerClipInfo(
                    id = "loop_abc",
                    displayName = "Road Trip Note",
                    filePath = "/data/user/0/com.basilyok.looprec/files/saved_loops/loop_abc.m4a",
                    durationMs = 45_000L
                )
            )
        )
        assertEquals("loop_saved", saveOk[TaskerProtocol.VAR_STATUS])
        assertEquals("loop_abc", saveOk[TaskerProtocol.VAR_CLIP_ID])
        assertEquals("Road Trip Note", saveOk[TaskerProtocol.VAR_CLIP_NAME])
        assertEquals(
            "/data/user/0/com.basilyok.looprec/files/saved_loops/loop_abc.m4a",
            saveOk[TaskerProtocol.VAR_CLIP_PATH]
        )
        assertEquals("45000", saveOk[TaskerProtocol.VAR_CLIP_DURATION_MS])
        assertFalse(saveOk.containsKey(TaskerProtocol.VAR_ERR_MSG))

        val errMap = TaskerProtocol.buildResultMap(
            TaskerCommandResult(
                success = false,
                status = "not_recording",
                isRecording = false,
                errorMessage = "LoopRec is not currently recording."
            )
        )
        assertEquals("not_recording", errMap[TaskerProtocol.VAR_STATUS])
        assertEquals("false", errMap[TaskerProtocol.VAR_IS_RECORDING])
        assertEquals("LoopRec is not currently recording.", errMap[TaskerProtocol.VAR_ERR_MSG])
    }

    @Test
    fun `TaskerCommandBus correlates register, complete, awaitIfPending, and remove safely`() = runTest {
        val (requestId, deferred) = TaskerCommandBus.register()
        assertFalse(deferred.isCompleted)

        val expected = TaskerCommandResult(
            success = true,
            status = "buffer_reset",
            isRecording = true,
            isExtendedCapture = false
        )
        TaskerCommandBus.complete(requestId, expected)

        val awaited = TaskerCommandBus.awaitIfPending(requestId)
        assertEquals(expected, awaited)
        assertEquals(expected, deferred.await())

        TaskerCommandBus.remove(requestId)
        assertNull(TaskerCommandBus.awaitIfPending(requestId))

        // Null-safe no-ops
        TaskerCommandBus.complete(null, expected)
        TaskerCommandBus.remove(null)
        assertNull(TaskerCommandBus.awaitIfPending(null))

        // Removing an active request cancels it
        val (id2, deferred2: CompletableDeferred<TaskerCommandResult>) = TaskerCommandBus.register()
        TaskerCommandBus.remove(id2)
        assertTrue(deferred2.isCancelled)
    }

    @Test
    fun `registerSavedClip with titleManuallyEdited preserves custom Tasker title over AI title`() = runTest {
        val repo = SavedClipsRepository(
            context = null,
            clipsDir = File(tempDir, "saved_loops"),
            enableMediaRetrieverFallback = false
        )
        val audio = File(tempDir, "saved_loops/loop_tasker.m4a").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }

        val saved = repo.registerSavedClip(
            id = "loop_tasker",
            audioFile = audio,
            createdAtEpochMs = 1_700_000_000_000L,
            durationMs = 10_000L,
            sizeBytes = 4L,
            sampleRateHz = 24_000,
            channelCount = 1,
            bitRateBps = 64_000,
            customTitle = "Car Idea",
            titleManuallyEdited = true
        )
        assertEquals("Car Idea", saved.displayName)
        assertTrue(saved.titleManuallyEdited)

        repo.applyTranscriptionResult(
            "loop_tasker",
            ClipTranscript(provider = "deepgram", aiTitle = "Ignored AI Title")
        )
        val afterAi = repo.getClipById("loop_tasker")
        assertNotNull(afterAi)
        assertEquals("Car Idea", afterAi!!.displayName)
    }
}
