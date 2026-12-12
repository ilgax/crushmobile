package dev.ilgax.crushmobile.data

import dev.ilgax.crushmobile.api.CrushJson
import dev.ilgax.crushmobile.domain.chat.PendingAttachment
import dev.ilgax.crushmobile.domain.offline.Draft
import dev.ilgax.crushmobile.domain.offline.DraftAttachment
import dev.ilgax.crushmobile.domain.offline.DraftFile
import dev.ilgax.crushmobile.domain.offline.DraftKey
import dev.ilgax.crushmobile.domain.offline.DraftStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * [DraftStore]: one small JSON per draft in [dir]; attachment bytes are files in [blobDir] (the app's cache dir, which
 * the system may empty: a draft then comes back without those files). Blob names are content hashes, so the
 * debounced saves while typing do not rewrite the bytes, and a cleared draft removes its blobs.
 */
public class FileDraftStore(private val dir: File, private val blobDir: File) : DraftStore {
    private val lock = Mutex()

    private fun file(key: DraftKey) = File(dir, keyHash(key.connectionId, key.workspace, key.sessionKey) + ".json")
    private fun prefix(key: DraftKey) = keyHash(key.connectionId, key.workspace, key.sessionKey) + "_"

    override suspend fun load(key: DraftKey): Draft? = lock.withLock {
        withContext(Dispatchers.IO) {
            val f = file(key)
            if (!f.isFile) return@withContext null
            try {
                val d = CrushJson.decodeFromString(DraftFile.serializer(), f.readText())
                val atts = d.attachments.mapIndexedNotNull { i, a ->
                    val b = File(blobDir, a.blob)
                    if (b.isFile) PendingAttachment(i + 1L, a.name, a.mimeType, b.readBytes(), a.path) else null
                }
                Draft(d.text, atts).takeUnless { it.isEmpty }
            } catch (_: Exception) {
                null
            }
        }
    }

    override suspend fun save(key: DraftKey, draft: Draft) {
        if (draft.isEmpty) return clear(key)
        lock.withLock {
            withContext(Dispatchers.IO) {
                blobDir.mkdirs()
                val p = prefix(key)
                val refs = draft.attachments.map { a ->
                    val blob = p + sha256Hex(a.bytes)
                    val f = File(blobDir, blob)
                    if (!f.isFile) atomicWrite(f, a.bytes)
                    DraftAttachment(a.name, a.mimeType, blob, a.path)
                }
                atomicWrite(file(key), CrushJson.encodeToString(DraftFile.serializer(), DraftFile(draft.text, refs)).toByteArray())
                val keep = refs.map { it.blob }.toSet()
                blobDir.listFiles { f -> f.name.startsWith(p) && f.name !in keep }?.forEach { it.delete() }
            }
        }
    }

    override suspend fun clear(key: DraftKey) {
        lock.withLock {
            withContext(Dispatchers.IO) {
                file(key).delete()
                val p = prefix(key)
                blobDir.listFiles { f -> f.name.startsWith(p) }?.forEach { it.delete() }
            }
        }
    }

    override suspend fun clearAll() {
        lock.withLock {
            withContext(Dispatchers.IO) {
                dir.listFiles()?.forEach { it.delete() }
                blobDir.listFiles()?.forEach { it.delete() }
            }
        }
    }
}
