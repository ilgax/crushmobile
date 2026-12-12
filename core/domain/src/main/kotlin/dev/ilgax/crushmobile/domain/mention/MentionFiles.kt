package dev.ilgax.crushmobile.domain.mention

import dev.ilgax.crushmobile.domain.chat.AttachmentRules
import dev.ilgax.crushmobile.domain.chat.ModelInfo
import dev.ilgax.crushmobile.domain.chat.PendingAttachment
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.coroutines.launch
import java.time.Instant

/** The files of the workspace on the machine that runs Crush, which the `@` mention lists and reads (D77). Paths are relative to the workspace. */
public interface MentionFileSource {
    /** `ListDirectory(".", nil, depth, limit)` as the completions load it: sorted, directories without the slash. 0 means no limit. */
    public suspend fun list(depth: Int, limit: Int): List<String>

    /** When [path] was last modified, or null when that cannot be told. */
    public suspend fun modTime(path: String): Instant?

    /** The bytes of [path]; null for a directory and on any error (the TUI lets the model handle it later). */
    public suspend fun read(path: String): ByteArray?
}

/** `options.tui.completions.{max_depth,max_items}` of the resolved config (`Completions.Limits`): 0 is no limit. */
public data class MentionLimits(val depth: Int, val items: Int) {
    public companion object {
        public fun of(config: JsonElement?): MentionLimits {
            val c = (((config as? JsonObject)?.get("options") as? JsonObject)?.get("tui") as? JsonObject)?.get("completions") as? JsonObject
            fun n(k: String) = ((c?.get(k) as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.0).toInt().coerceAtLeast(0)
            return MentionLimits(n("max_depth"), n("max_items"))
        }
    }
}

/**
 * The files a session read through `@` mentions, as absolute paths (the TUI's `sessionFileReads`). They are recorded with the
 * server's file tracker when a prompt goes out. A chat that has no session yet keeps its list under null; it moves to the
 * session when that is made.
 */
public class FileReadLog {
    private val lock = Any()
    private val lists = HashMap<String?, MutableList<String>>()

    public fun add(session: String?, path: String): Unit = synchronized(lock) { lists.getOrPut(session) { ArrayList() } += path }

    public fun contains(session: String?, path: String): Boolean = synchronized(lock) { lists[session]?.contains(path) == true }

    public fun paths(session: String?): List<String> = synchronized(lock) { lists[session]?.toList().orEmpty() }

    public fun clear(session: String?): Unit = synchronized(lock) { lists.remove(session) }

    /** The reads made before the session existed now belong to [session]. */
    public fun bind(session: String): Unit = synchronized(lock) {
        val pending = lists.remove(null) ?: return
        lists.getOrPut(session) { ArrayList() }.addAll(pending)
    }
}

/** What picking a file from the `@` list leads to (`insertFileCompletion`). */
public sealed interface MentionOutcome {
    /** Nothing is attached and nothing is said: a file the session already read, a directory, a read that failed. */
    public data object None : MentionOutcome

    /** The path stays in the text; this is why nothing is attached. */
    public data class Warn(val message: String) : MentionOutcome

    public class Attach(public val attachment: PendingAttachment) : MentionOutcome
}

internal object MentionPick {
    /** The checks `insertFileCompletion` makes before it touches the file: the model must take an image or audio. */
    fun mediaRefusal(path: String, model: ModelInfo?): String? = AttachmentRules.mentionMediaRefusal(path, model)

    /** `filepath.Abs(path)` with [workspace] as the working directory; [path] is clean and relative. */
    fun absolute(workspace: String, path: String): String = workspace.trimEnd('/') + "/" + path

    fun baseName(path: String): String = path.substringAfterLast('/')
}

/**
 * What the TUI does for every path of `sessionFileReads` when a prompt goes out (`ui.go` ~6516): records the read with the
 * server's file tracker, then starts the language server for the file. The records are made before the prompt is sent (the
 * TUI races them); a failed call is ignored. Starting a language server can take a while, so it runs on [scope].
 */
internal suspend fun recordFileReads(
    connection: dev.ilgax.crushmobile.api.WorkspaceConnection,
    api: dev.ilgax.crushmobile.api.CrushApi,
    log: FileReadLog,
    sessionId: String,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    val paths = log.paths(sessionId)
    if (paths.isEmpty()) return
    for (p in paths) ignoringFailures { connection.withWorkspace { api.recordFileRead(it, sessionId, p) } }
    scope.launch { for (p in paths) ignoringFailures { connection.withWorkspace { api.startLsp(it, p) } } }
}

private suspend fun ignoringFailures(block: suspend () -> Unit) {
    try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { }
}
