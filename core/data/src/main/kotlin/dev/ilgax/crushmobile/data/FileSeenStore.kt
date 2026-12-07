package dev.ilgax.crushmobile.data

import dev.ilgax.crushmobile.domain.session.SeenStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/** [SeenStore] as one small JSON file per connection and workspace under [dir]. */
public class FileSeenStore(private val dir: File) : SeenStore {
    private val lock = Mutex()
    private val ser = MapSerializer(String.serializer(), Long.serializer())

    private fun file(connectionId: String, workspace: String) = File(dir, keyHash(connectionId, workspace) + ".json")

    override suspend fun load(connectionId: String, workspace: String): Map<String, Long> = lock.withLock {
        withContext(Dispatchers.IO) {
            try {
                file(connectionId, workspace).takeIf { it.isFile }?.let { Json.decodeFromString(ser, it.readText()) } ?: emptyMap()
            } catch (_: Exception) {
                emptyMap()
            }
        }
    }

    override suspend fun save(connectionId: String, workspace: String, seen: Map<String, Long>) {
        lock.withLock {
            withContext(Dispatchers.IO + NonCancellable) {
                atomicWrite(file(connectionId, workspace), Json.encodeToString(ser, seen).toByteArray())
            }
        }
    }
}
