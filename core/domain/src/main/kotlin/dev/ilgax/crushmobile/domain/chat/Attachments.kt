package dev.ilgax.crushmobile.domain.chat

import dev.ilgax.crushmobile.api.model.Attachment
import java.util.Base64

/** A file waiting to go out with the next prompt (D53). The bytes are kept until the prompt is sent. */
public class PendingAttachment(
    public val id: Long,
    public val name: String,
    public val mimeType: String,
    public val bytes: ByteArray,
    /** The file's path in the workspace when it came from an `@` mention (D77); sent as `file_path`, as the TUI does. */
    public val path: String? = null,
) {
    public val isImage: Boolean get() = mimeType.startsWith("image/")
    public val isText: Boolean get() = mimeType.startsWith("text/")
    public val isAudio: Boolean get() = mimeType.startsWith("audio/")

    /** The wire form, as the TUI sends it: the file name as both path and name (a mentioned file: its path), the bytes base64 in `content`. */
    public fun toWire(): Attachment = Attachment(
        filePath = path ?: name, fileName = name, mimeType = mimeType, content = Base64.getEncoder().encodeToString(bytes),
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

    /** `common.IsImagePath`: the extensions `.jpg`, `.jpeg` and `.png`, in any case. */
    public fun isImagePath(path: String): Boolean = path.lowercase().let { p -> IMAGE_EXTENSIONS.any { p.endsWith(it) } }

    /** `common.IsAudioPath`. */
    public fun isAudioPath(path: String): Boolean = path.lowercase().let { p -> AUDIO_EXTENSIONS.any { p.endsWith(it) } }

    private val IMAGE_EXTENSIONS = listOf(".jpg", ".jpeg", ".png")
    private val AUDIO_EXTENSIONS = listOf(".mp3", ".wav", ".m4a", ".aac", ".ogg", ".flac")

    /**
     * Why a file picked with `@` is not read (`insertFileCompletion`): only the extension is looked at, and the model must take
     * images or audio. There is no size cap on this path, unlike the file picker.
     */
    public fun mentionMediaRefusal(path: String, model: ModelInfo?): String? = when {
        isImagePath(path) && model?.vision != true -> "The current model does not support image attachments"
        isAudioPath(path) && model?.audio != true -> "The current model does not support audio attachments"
        else -> null
    }

    /** The warning when an attachment arrives from `@` and the model's limit is used up (`attachmentsLimitReached`), or null. */
    public fun mentionLimitRefusal(attached: Int, model: ModelInfo?): String? =
        if (model != null && model.maxAttachments > 0 && attached >= model.maxAttachments) "Maximum attachment reached for this session (${model.maxAttachments})" else null

    /** The TUI sends a prompt only with text or with a text attachment (images alone do not start a turn). */
    public fun canSend(prompt: String, attachments: List<PendingAttachment>): Boolean =
        prompt.isNotBlank() || attachments.any { it.isText }
}
