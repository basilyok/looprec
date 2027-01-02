package com.basilyok.looprec.tasker

enum class TaskerControlAction(
    val id: String,
    val title: String,
    val blurb: String,
    val description: String,
    val supportsCustomTitle: Boolean,
    val aliases: List<String>
) {
    START_RECORDING(
        id = "start_recording",
        title = "Start Loop Recording",
        blurb = "Start loop recording (uses current app settings)",
        description = "Starts rolling loop recording using your current loop length and quality settings.",
        supportsCustomTitle = false,
        aliases = listOf("start", "record", "start_loop", "start_loop_recording")
    ),
    SAVE_LOOP(
        id = "save_loop",
        title = "Save Buffered",
        blurb = "Save buffered loop (uses current app settings)",
        description = "Saves the current rolling buffer (last X) as a clip while recording continues.",
        supportsCustomTitle = true,
        aliases = listOf("save", "save_buffered", "save_buffered_loop", "save_last")
    ),
    SAVE_AND_CONTINUE(
        id = "save_and_continue",
        title = "Save Buffered & Keep Recording",
        blurb = "Save buffered & keep recording (uses current app settings)",
        description = "Pins the buffered pre-roll and continues recording an extended clip.",
        supportsCustomTitle = false,
        aliases = listOf(
            "save_continue",
            "save_and_keep_recording",
            "save_buffered_and_keep_recording",
            "save_loop_and_continue",
            "extend",
            "start_extended"
        )
    ),
    FINISH_CLIP(
        id = "finish_clip",
        title = "Finish & Save Clip",
        blurb = "Finish & save extended clip",
        description = "Finishes and saves an active Save & Keep Recording clip while loop recording continues.",
        supportsCustomTitle = true,
        aliases = listOf("finish", "finish_extended", "finish_and_save_clip", "finish_extended_clip", "save_clip")
    ),
    DISCARD_CLIP(
        id = "discard_clip",
        title = "Discard Clip",
        blurb = "Discard extended clip",
        description = "Cancels an active Save & Keep Recording clip without saving while loop recording continues.",
        supportsCustomTitle = false,
        aliases = listOf("discard", "cancel_clip", "discard_extended_clip")
    ),
    RESET_LOOP(
        id = "reset_loop",
        title = "Reset Loop",
        blurb = "Reset loop buffer",
        description = "Clears the rolling audio buffer without stopping recording.",
        supportsCustomTitle = false,
        aliases = listOf("reset", "clear", "clear_buffer")
    ),
    STOP_RECORDING(
        id = "stop_recording",
        title = "Stop Recording",
        blurb = "Stop loop recording",
        description = "Stops loop recording (automatically saves any active extended clip first).",
        supportsCustomTitle = false,
        aliases = listOf("stop", "stop_loop")
    ),
    GET_STATUS(
        id = "get_status",
        title = "Get Status",
        blurb = "Get recording status (no side effects)",
        description = "Reads whether LoopRec is recording without changing anything. Sets %looprec_is_recording, %looprec_is_extended, and %looprec_buffered_ms in the calling task.",
        supportsCustomTitle = false,
        aliases = listOf("status", "query", "is_recording", "get_recording_status", "check_status")
    );

    /** Query-only actions return Tasker variables but have no effect, so they are useless as shortcuts. */
    val isQueryOnly: Boolean
        get() = this == GET_STATUS

    companion object {
        /** Actions that change recorder state (offered as launcher / Tasker App → Shortcut entries). */
        val controlActions: List<TaskerControlAction>
            get() = entries.filterNot { it.isQueryOnly }

        fun fromIdOrAlias(raw: String?): TaskerControlAction? {
            val trimmed = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            val slug = trimmed
                .replace("&", " and ")
                .replace(Regex("[\\s\\-]+"), "_")
                .trim('_')
            return entries.firstOrNull { action ->
                action.id == trimmed ||
                    action.id == slug ||
                    action.name.lowercase() == trimmed ||
                    action.name.lowercase() == slug ||
                    action.title.lowercase() == trimmed ||
                    action.aliases.any { it == trimmed || it == slug }
            }
        }
    }
}
