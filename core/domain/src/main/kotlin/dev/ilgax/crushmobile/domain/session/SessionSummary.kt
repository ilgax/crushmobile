package dev.ilgax.crushmobile.domain.session

import dev.ilgax.crushmobile.api.CrushApi
import dev.ilgax.crushmobile.api.CrushApiException
import dev.ilgax.crushmobile.api.model.Session
import java.io.IOException

/** Rules around summarizing a session (D63), pure so they are unit-tested. */
public object SessionSummary {
    /** What the app says while the agent works, as the slash command already did. */
    public const val BUSY: String = "Agent is busy, please wait before summarizing session..."

    /** Shown when a preview finds nothing to compact (the server answers an empty checkpoint). */
    public const val NOTHING: String = "Nothing to summarize yet."

    /**
     * Whether "Undo summarize" applies: the server undoes the checkpoint the session points at (`RestoreSummarize` fails
     * with "this session has no compaction to undo" when `SummaryMessageID` is empty), and `summary_message_id` is that field.
     */
    public fun canUndo(session: Session?): Boolean = session?.summaryMessageId?.isNotBlank() == true

    /** The text to show for a failed summarize, preview or undo: the server's own message, with the busy case in the app's words. */
    public fun errorText(e: IOException): String {
        val raw = (e.message ?: "Failed").replace(Regex("^HTTP \\d+: "), "")
        return if (raw.contains(CrushApi.SESSION_BUSY)) BUSY else raw
    }

    /** True when [e] is the server's answer to a request made while the session works. */
    public fun isBusy(e: IOException): Boolean = e is CrushApiException && e.message.orEmpty().contains(CrushApi.SESSION_BUSY)
}
