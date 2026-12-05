package dev.ilgax.crushmobile.domain.chat

import dev.ilgax.crushmobile.api.model.Attachment
import java.util.Base64

/** A file waiting to go out with the next prompt (D53). The bytes are kept until the prompt is sent. */
public class PendingAttachment(
    public val id: Long,
    public val name: String,
    public val mimeType: String,
    public val bytes: ByteArray,
) {
    public val isImage: Boolean get() = mimeType.startsWith("image/")
    public val isText: Boolean get() = mimeType.startsWith("text/")
    public val isAudio: Boolean get() = mimeType.startsWith("audio/")

    /** The wire form, as the TUI sends it: the file name as both path and name, the bytes base64 in `content`. */
    public fun toWire(): Attachment = Attachment(
        filePath = name, fileName = name, mimeType = mimeType, content = Base64.getEncoder().encodeToString(bytes),
    )
}

/** The attachment rules of the TUI (`ui.go`, `model_selection.go`), pure so they are unit-tested. */
public object AttachmentRules {
    /** `common.MaxAttachmentSize`: 5 MB. */
    public const val MAX_BYTES: Long = 5L * 1024 * 1024

    /** `pasteLinesThreshold`: more lines than this turn a paste into a file. */
    public const val PASTE_LINES: Int = 10

    /** `pasteColsThreshold`: a longer line (in bytes) does too. */
    public const val PASTE_COLS: Int = 1000

    private val PASTE_NAME = Regex("""paste_(\d+)\.""")

    /** True when pasted [text] should become a `paste_N.txt` attachment instead of text in the box. */
    public fun pasteBecomesFile(text: String): Boolean {
        var lines = 0
        for (line in text.replace("\r\n", "\n").split("\n")) {
            lines++
            if (lines > PASTE_LINES || line.toByteArray(Charsets.UTF_8).size > PASTE_COLS) return true
        }
        return false
    }

    /** The next `paste_N.<ext>` name: one more than the highest paste number among [existing] (the TUI's `pasteIdx`). */
    public fun nextPasteName(existing: List<String>, ext: String): String {
        val n = existing.mapNotNull { PASTE_NAME.find(it)?.groupValues?.get(1)?.toIntOrNull() }.maxOrNull() ?: 0
        return "paste_${n + 1}.$ext"
    }

    /** Why [candidate] cannot be added to [current], or null when it can. [model] null means unknown, which the TUI treats as "no vision, no audio". */
    public fun refusal(candidate: PendingAttachment, current: List<PendingAttachment>, model: ModelInfo?): String? = when {
        candidate.bytes.size > MAX_BYTES -> "File too large, max 5MB"
        candidate.isImage && model?.vision != true -> "The current model does not support image attachments"
        candidate.isAudio && model?.audio != true -> "The current model does not support audio attachments"
        model != null && model.maxAttachments > 0 && current.size >= model.maxAttachments ->
            "This model takes at most ${model.maxAttachments} attachments"
        else -> null
    }

    /** The TUI sends a prompt only with text or with a text attachment (images alone do not start a turn). */
    public fun canSend(prompt: String, attachments: List<PendingAttachment>): Boolean =
        prompt.isNotBlank() || attachments.any { it.isText }
}
