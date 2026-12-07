package dev.ilgax.crushmobile.data

import dev.ilgax.crushmobile.api.CrushJson
import dev.ilgax.crushmobile.api.model.Session
import dev.ilgax.crushmobile.domain.offline.LruEntry
import dev.ilgax.crushmobile.domain.offline.SnapshotLru
import dev.ilgax.crushmobile.domain.offline.SnapshotStore
import dev.ilgax.crushmobile.domain.offline.TranscriptSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

/**
 * [SnapshotStore] as JSON files under [dir]: per connection a folder with `sessions-<workspace>.json`, one
 * `t-<workspace,session>.json` per transcript and an `index.json` of the transcripts by last opened. At most
 * [limit] transcripts are kept per connection; the least recently opened go first.
 */
public class FileSnapshotStore(
    private val dir: File,
    private val limit: Int = SnapshotLru.LIMIT,
    private val clock: () -> Long = System::currentTimeMillis,
) : SnapshotStore {
    private val lock = Mutex()
    private val indexSer = ListSerializer(LruEntry.serializer())
    private val sessionsSer = ListSerializer(Session.serializer())

    private fun conn(connectionId: String) = File(dir, keyHash(connectionId))
    private fun sessionsFile(c: String, ws: String) = File(conn(c), "sessions-" + keyHash(ws) + ".json")
    private fun transcriptName(ws: String, sid: String) = "t-" + keyHash(ws, sid) + ".json"

    private fun readIndex(c: String): List<LruEntry> = try {
        val f = File(conn(c), "index.json")
        if (f.isFile) CrushJson.decodeFromString(indexSer, f.readText()) else emptyList()
    } catch (_: Exception) {
        emptyList()
    }

    private fun touch(c: String, ws: String, sid: String) {
        val entry = LruEntry(ws, sid, transcriptName(ws, sid), clock())
        val (kept, evicted) = SnapshotLru.touch(readIndex(c), entry, limit)
        evicted.forEach { File(conn(c), it.file).delete() }
        atomicWrite(File(conn(c), "index.json"), CrushJson.encodeToString(indexSer, kept).toByteArray())
    }

    override suspend fun loadSessions(connectionId: String, workspace: String): List<Session>? = lock.withLock {
        withContext(Dispatchers.IO) {
            try {
                sessionsFile(connectionId, workspace).takeIf { it.isFile }?.let { CrushJson.decodeFromString(sessionsSer, it.readText()) }
            } catch (_: Exception) {
                null
            }
        }
    }

    override suspend fun saveSessions(connectionId: String, workspace: String, sessions: List<Session>) {
        lock.withLock {
            withContext(Dispatchers.IO + NonCancellable) {
                atomicWrite(sessionsFile(connectionId, workspace), CrushJson.encodeToString(sessionsSer, sessions).toByteArray())
            }
        }
    }

    override suspend fun loadTranscript(connectionId: String, workspace: String, sessionId: String): TranscriptSnapshot? = lock.withLock {
        withContext(Dispatchers.IO) {
            try {
                val f = File(conn(connectionId), transcriptName(workspace, sessionId))
                if (!f.isFile) return@withContext null
                val t = CrushJson.decodeFromString(TranscriptSnapshot.serializer(), f.readText())
                touch(connectionId, workspace, sessionId)
                t
            } catch (_: Exception) {
                null
            }
        }
    }

    override suspend fun saveTranscript(connectionId: String, workspace: String, snapshot: TranscriptSnapshot) {
        lock.withLock {
            withContext(Dispatchers.IO + NonCancellable) {
                atomicWrite(
                    File(conn(connectionId), transcriptName(workspace, snapshot.sessionId)),
                    CrushJson.encodeToString(TranscriptSnapshot.serializer(), snapshot).toByteArray(),
                )
                touch(connectionId, workspace, snapshot.sessionId)
            }
        }
    }

    override suspend fun clearAll() {
        lock.withLock { withContext(Dispatchers.IO) { dir.deleteRecursively() } }
    }
}
