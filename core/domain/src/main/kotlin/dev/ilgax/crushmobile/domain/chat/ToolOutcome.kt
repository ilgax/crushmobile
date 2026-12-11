package dev.ilgax.crushmobile.domain.chat

import dev.ilgax.crushmobile.api.model.ToolResult

/**
 * How a tool call ended when the user, not the tool, ended it (`message.ToolResultOutcome`). The TUI shows these under a
 * calm WARN tag instead of ERROR (`toolWarningOutcome`, `toolErrorText` in `internal/ui/chat/tools.go`).
 */
public enum class ToolOutcome(public val wire: String, public val text: String) {
    Denied("denied", "Permission denied."),
    Cancelled("cancelled", "Cancelled."),
    Interrupted("interrupted", "Tool call interrupted.");

    public companion object {
        private const val INTERRUPTED_PREFIX = "tool call was interrupted and did not produce a result"

        /**
         * The typed `outcome` of [result]; messages written before the field existed only have prose, so those fall back
         * to the TUI's text match. Null for an ordinary success or failure.
         */
        public fun of(result: ToolResult?): ToolOutcome? {
            if (result == null) return null
            entries.firstOrNull { it.wire == result.outcome }?.let { return it }
            val content = result.content.lowercase()
            return when {
                "user denied permission" in content -> Denied
                "user cancelled" in content -> Cancelled
                content.startsWith(INTERRUPTED_PREFIX) -> Interrupted
                else -> null
            }
        }
    }
}
