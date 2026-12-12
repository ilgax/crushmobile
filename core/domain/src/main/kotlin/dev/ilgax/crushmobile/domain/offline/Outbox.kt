package dev.ilgax.crushmobile.domain.offline

import dev.ilgax.crushmobile.api.ConflictException
import dev.ilgax.crushmobile.api.CrushApiException
import dev.ilgax.crushmobile.api.ServerShuttingDownException
import dev.ilgax.crushmobile.domain.chat.PendingAttachment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.IOException

/** An attachment of an outbox prompt; its bytes live in the store under [blob]. */
@Serializable
public data class OutboxAttachment(val name: String, val mimeType: String, val blob: String, val size: Int, val path: String? = null)

/**
 * A prompt that has not been accepted by the server yet. [id] doubles as the run id of the send, so a retry after a lost
 * answer is the same request. [error] set means the server refused it (shown as failed, Retry or Cancel).
 */
@Serializable
public data class OutboxItem(
    val id: String,
    val connectionId: String,
    val workspace: String,
    val sessionId: String,
    val prompt: String,
    val attachments: List<OutboxAttachment> = emptyList(),
    val hidden: Boolean = false,
    val createdAt: Long = 0L,
    val error: String? = null,
) {
    val failed: Boolean get() = error != null
}

/** Persistent, ordered store of prompts waiting to be sent (D58). */
public interface OutboxStore {
    /** Every item of every connection, oldest first. */
    public val items: StateFlow<List<OutboxItem>>

    public suspend fun add(
        connectionId: String, workspace: String, sessionId: String, prompt: String,
        attachments: List<PendingAttachment>, hidden: Boolean, id: String,
    ): OutboxItem

    /** Removes the item and its attachment files. */
    public suspend fun remove(id: String)

    public suspend fun markFailed(id: String, error: String)

    /**
     * Durably rewrites the items of [connectionId]/[workspace] filed under [ChatOutbox.NEW] to [sessionId], once the
     * session they wait for exists, so a retry after a dropped send reuses it.
     */
    public suspend fun bindNew(connectionId: String, workspace: String, sessionId: String)

    /** Clears a failure so the item is sent again. */
    public suspend fun retry(id: String)

    /** The bytes of [item]'s attachments; throws [AttachmentMissingException] when a file is gone. */
    public suspend fun readAttachments(item: OutboxItem): List<PendingAttachment>
}

public class AttachmentMissingException(message: String) : Exception(message)

/** Sends outbox items in order, one at a time, and removes one only after the server accepted it. */
public class OutboxFlusher(private val store: OutboxStore) {
    public enum class Outcome {
        /** Nothing left to send (items may remain as failed). */
        Done,

        /** The connection failed; the rest waits for the next try. */
        Retry,
    }

    /**
     * Flushes the pending items of [connectionId]/[workspace]. [send] must return only once the server accepted the
     * prompt. A failed item holds back the later items of its own session (order matters in a conversation).
     */
    public suspend fun flush(
        connectionId: String,
        workspace: String,
        sessionExists: (String) -> Boolean,
        create: suspend () -> String = { throw IOException("no session can be created") },
        send: suspend (OutboxItem, List<PendingAttachment>) -> Unit,
    ): Outcome {
        val blocked = HashSet<String>()
        // Items of [ChatOutbox.NEW] (written before the first message made a session) share the one session made for them.
        var created: String? = null
        for (item in store.items.value) {
            if (item.connectionId != connectionId || item.workspace != workspace) continue
            if (item.sessionId in blocked) continue
            if (item.failed) { blocked += item.sessionId; continue }
            val fresh = item.sessionId == ChatOutbox.NEW
            if (!fresh && !sessionExists(item.sessionId)) {
                store.markFailed(item.id, "The session no longer exists")
                blocked += item.sessionId
                continue
            }
            try {
                val atts = store.readAttachments(item)
                if (fresh) {
                    val sid = created ?: create().also { store.bindNew(connectionId, workspace, it); created = it }
                    send(item.copy(sessionId = sid), atts)
                } else send(item, atts)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AttachmentMissingException) {
                store.markFailed(item.id, e.message ?: "An attachment is missing")
                blocked += item.sessionId
                continue
            } catch (e: ConflictException) {
                return Outcome.Retry // agent not attached yet or workspace closing: not the prompt's fault
            } catch (e: ServerShuttingDownException) {
                return Outcome.Retry
            } catch (e: CrushApiException) {
                store.markFailed(item.id, e.message ?: "The server refused the prompt")
                blocked += item.sessionId
                continue
            } catch (e: IOException) {
                return Outcome.Retry
            } catch (e: Exception) {
                store.markFailed(item.id, e.message ?: e.javaClass.simpleName)
                blocked += item.sessionId
                continue
            }
            withContext(NonCancellable) { store.remove(item.id) }
        }
        return Outcome.Done
    }
}

/** The outbox as one chat sees it: where its prompts are filed. */
public class ChatOutbox(public val store: OutboxStore, public val connectionId: String, public val workspace: String) {
    public companion object {
        /** The session id of a prompt filed before its session exists (the first message of a new session); the flush creates the session. */
        public const val NEW: String = ""
    }

    public fun items(sessionId: String): List<OutboxItem> =
        store.items.value.filter { it.connectionId == connectionId && it.workspace == workspace && it.sessionId == sessionId }

    /** True when something of the session waits (pending or failed): newer prompts must queue behind it. */
    public fun hasItems(sessionId: String): Boolean = items(sessionId).isNotEmpty()

    public suspend fun add(sessionId: String, prompt: String, attachments: List<PendingAttachment>, hidden: Boolean, id: String): OutboxItem =
        store.add(connectionId, workspace, sessionId, prompt, attachments, hidden, id)
}
