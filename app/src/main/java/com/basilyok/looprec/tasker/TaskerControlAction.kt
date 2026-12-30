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
        title = "Start Recording",
        blurb = "Start loop recording",
        description = "Starts the rolling audio loop recording service.",
        supportsCustomTitle = false,
        aliases = listOf("start", "record")
    ),
    SAVE_LOOP(
        id = "save_loop",
        title = "Save Loop",
        blurb = "Save buffered loop",
        description = "Saves the current rolling buffer as a clip while recording continues.",
        supportsCustomTitle = true,
        aliases = listOf("save", "save_buffered")
    ),
    SAVE_AND_CONTINUE(
        id = "save_and_continue",
        title = "Save Loop & Continue",
        blurb = "Save loop and continue recording",
        description = "Pins the buffered pre-roll and continues recording an extended clip.",
        supportsCustomTitle = false,
        aliases = listOf("save_continue", "save_and_keep_recording", "extend", "start_extended")
    ),
    FINISH_CLIP(
        id = "finish_clip",
        title = "Finish Extended Clip",
        blurb = "Finish and save extended clip",
        description = "Finishes and saves an active Save & Continue clip while loop recording continues.",
        supportsCustomTitle = true,
        aliases = listOf("finish", "finish_extended")
    ),
    DISCARD_CLIP(
        id = "discard_clip",
        title = "Discard Extended Clip",
        blurb = "Discard extended clip",
        description = "Cancels an active Save & Continue clip without saving while loop recording continues.",
        supportsCustomTitle = false,
        aliases = listOf("discard", "cancel_clip")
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
        aliases = listOf("stop")
    );

    companion object {
        fun fromIdOrAlias(raw: String?): TaskerControlAction? {
            val normalized = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { action ->
                action.id == normalized ||
                    action.name.lowercase() == normalized ||
                    action.aliases.any { it == normalized }
            }
        }
    }
}
