package dev.ilgax.crushmobile.data

import dev.ilgax.crushmobile.api.CrushJson
import dev.ilgax.crushmobile.domain.chat.PendingAttachment
import dev.ilgax.crushmobile.domain.offline.AttachmentMissingException
import dev.ilgax.crushmobile.domain.offline.ChatOutbox
import dev.ilgax.crushmobile.domain.offline.OutboxAttachment
import dev.ilgax.crushmobile.domain.offline.OutboxItem
import dev.ilgax.crushmobile.domain.offline.OutboxStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.util.UUID

/** [OutboxStore] in `outbox.json` under [dir]; attachment bytes are files in `dir/blobs`. Survives restarts. */
public class FileOutboxStore(
    private val dir: File,
    private val clock: () -> Long = System::currentTimeMillis,
) : OutboxStore {
    private val file = File(dir, "outbox.json")
    private val blobs = File(dir, "blobs")
    private val lock = Mutex()
    private val ser = ListSerializer(OutboxItem.serializer())
    private val _items = MutableStateFlow(read())
    override val items: StateFlow<List<OutboxItem>> = _items.asStateFlow()

    private fun read(): List<OutboxItem> = try {
        if (file.isFile) CrushJson.decodeFromString(ser, file.readText()) else emptyList()
    } catch (_: Exception) {
        emptyList()
    }

    private fun persist(list: List<OutboxItem>) {
        atomicWrite(file, CrushJson.encodeToString(ser, list).toByteArray())
        _items.value = list
    }

    override suspend fun add(
        connectionId: String, workspace: String, sessionId: String, prompt: String,
        attachments: List<PendingAttachment>, hidden: Boolean, id: String,
    ): OutboxItem = lock.withLock {
        withContext(Dispatchers.IO) {
            blobs.mkdirs()
            val refs = attachments.map { a ->
                val blob = UUID.randomUUID().toString()
                File(blobs, blob).writeBytes(a.bytes)
                OutboxAttachment(a.name, a.mimeType, blob, a.bytes.size, a.path)
            }
            val item = OutboxItem(id, connectionId, workspace, sessionId, prompt, refs, hidden, clock())
            // the same id twice (a retried send) is one item
            persist(_items.value.filterNot { it.id == id } + item)
            item
        }
    }

    override suspend fun remove(id: String) {
        lock.withLock {
            withContext(Dispatchers.IO) {
                val gone = _items.value.firstOrNull { it.id == id } ?: return@withContext
                persist(_items.value.filterNot { it.id == id })
                gone.attachments.forEach { File(blobs, it.blob).delete() }
            }
        }
    }

    override suspend fun markFailed(id: String, error: String) {
        lock.withLock { withContext(Dispatchers.IO) { persist(_items.value.map { if (it.id == id) it.copy(error = error) else it }) } }
    }

    override suspend fun bindNew(connectionId: String, workspace: String, sessionId: String) {
        lock.withLock {
            withContext(Dispatchers.IO) {
                persist(_items.value.map {
                    if (it.connectionId == connectionId && it.workspace == workspace && it.sessionId == ChatOutbox.NEW) it.copy(sessionId = sessionId) else it
                })
            }
        }
    }

    override suspend fun retry(id: String) {
        lock.withLock { withContext(Dispatchers.IO) { persist(_items.value.map { if (it.id == id) it.copy(error = null) else it }) } }
    }

    override suspend fun readAttachments(item: OutboxItem): List<PendingAttachment> = withContext(Dispatchers.IO) {
        item.attachments.mapIndexed { i, a ->
            val f = File(blobs, a.blob)
            if (!f.isFile) throw AttachmentMissingException("Attachment ${a.name} is no longer stored")
            PendingAttachment(i + 1L, a.name, a.mimeType, f.readBytes(), a.path)
        }
    }
}
