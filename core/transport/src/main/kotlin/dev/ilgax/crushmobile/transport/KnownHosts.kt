package dev.ilgax.crushmobile.transport

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.Base64

/** A host key remembered for a host: [keyType] (`ssh-ed25519`) and the raw public-key [blob]. */
public class StoredHostKey(public val keyType: String, public val blob: ByteArray) {
    public val fingerprintSha256: String get() = PresentedHostKey.fingerprintSha256(blob)
}

/**
 * Persistent memory of accepted host keys, keyed by the OpenSSH host spec
 * (`host`, or `[host]:port` when the port is not 22, see [PresentedHostKey.hostSpec]).
 * Android persistence comes later in `:core:data`.
 */
public interface KnownHostsStore {
    /** Keys remembered for [hostSpec]; empty when the host is unknown. */
    public fun lookup(hostSpec: String): List<StoredHostKey>

    /** Remembers [key] for [hostSpec]. */
    public fun add(hostSpec: String, key: StoredHostKey)

    /** Forgets every key of [hostSpec] (the deliberate step after a [HostKeyChangedException]). */
    public fun remove(hostSpec: String)

    /** Every remembered host spec with its keys, for a settings screen. */
    public fun all(): Map<String, List<StoredHostKey>>
}

/** Parses OpenSSH `known_hosts` lines into (hostSpec, key). Shared by the stores. */
internal object KnownHostsFormat {
    fun parse(text: String): List<Pair<String, StoredHostKey>> = buildList {
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            // Comments, markers (@cert-authority, @revoked) and hashed hosts (|1|salt|hash) are not supported.
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("@") || line.startsWith("|")) continue
            val f = line.split(Regex("\\s+"))
            if (f.size < 3) continue
            val blob = try { Base64.getDecoder().decode(f[2]) } catch (_: IllegalArgumentException) { continue }
            for (h in f[0].split(',')) add(h to StoredHostKey(f[1], blob))
        }
    }

    fun format(hostSpec: String, key: StoredHostKey): String =
        "$hostSpec ${key.keyType} ${Base64.getEncoder().encodeToString(key.blob)}"
}

/** Keeps keys in memory only (tests, or until the app persists them). Optionally seeded from `known_hosts` text. */
public class InMemoryKnownHostsStore(initial: String = "") : KnownHostsStore {
    private val entries = KnownHostsFormat.parse(initial).toMutableList()

    @Synchronized
    override fun lookup(hostSpec: String): List<StoredHostKey> = entries.filter { it.first == hostSpec }.map { it.second }

    @Synchronized
    override fun add(hostSpec: String, key: StoredHostKey) { entries += hostSpec to key }

    @Synchronized
    override fun remove(hostSpec: String) { entries.removeAll { it.first == hostSpec } }

    @Synchronized
    override fun all(): Map<String, List<StoredHostKey>> = entries.groupBy({ it.first }, { it.second })
}

/**
 * Stores keys in an OpenSSH `known_hosts` file, one `hostSpec keytype base64` line
 * per key, so the file is interchangeable with `ssh`. Entries are written in the
 * plain (unhashed) form, and hashed (`|1|...`) or marker (`@...`) lines already in
 * the file are ignored when reading but never rewritten. Wildcard patterns are not
 * supported; only exact host specs match.
 */
public class FileKnownHostsStore(private val path: Path) : KnownHostsStore {
    @Synchronized
    override fun lookup(hostSpec: String): List<StoredHostKey> {
        if (!Files.exists(path)) return emptyList()
        return KnownHostsFormat.parse(Files.readString(path)).filter { it.first == hostSpec }.map { it.second }
    }

    @Synchronized
    override fun add(hostSpec: String, key: StoredHostKey) {
        path.parent?.let { Files.createDirectories(it) }
        val needsNewline = Files.exists(path) && Files.size(path) > 0 &&
            Files.readAllBytes(path).last() != '\n'.code.toByte()
        val line = (if (needsNewline) "\n" else "") + KnownHostsFormat.format(hostSpec, key) + "\n"
        Files.writeString(path, line, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
    }

    @Synchronized
    override fun all(): Map<String, List<StoredHostKey>> {
        if (!Files.exists(path)) return emptyMap()
        return KnownHostsFormat.parse(Files.readString(path)).groupBy({ it.first }, { it.second })
    }

    /** Drops [hostSpec] from every line that names it; lines we do not understand are kept untouched. */
    @Synchronized
    override fun remove(hostSpec: String) {
        if (!Files.exists(path)) return
        val kept = Files.readString(path).lines().mapNotNull { line ->
            val f = line.trim().split(Regex("\\s+"), limit = 2)
            if (line.isBlank() || line.trim().startsWith("#") || line.trim().startsWith("@") || line.trim().startsWith("|") || f.size < 2) return@mapNotNull line
            val hosts = f[0].split(',')
            if (hostSpec !in hosts) return@mapNotNull line
            val rest = hosts - hostSpec
            if (rest.isEmpty()) null else rest.joinToString(",") + " " + f[1]
        }
        Files.writeString(path, kept.joinToString("\n").trimEnd('\n') + if (kept.any { it.isNotBlank() }) "\n" else "")
    }
}

/** Asks the user whether to trust a host seen for the first time. Blocking; called on the connecting thread. */
public fun interface HostKeyPrompt {
    /** @return true to trust and remember the key; false (or timing out) to abort the connection. */
    public fun confirmUnknown(host: String, port: Int, keyType: String, sha256Fingerprint: String): Boolean
}

/** The user declined an unknown host key. */
public class HostKeyRejectedException(
    public val host: String,
    public val port: Int,
    public val keyType: String,
    public val fingerprint: String,
) : IOException("Host key for $host:$port ($keyType $fingerprint) was not trusted")

/**
 * The host presents a key that differs from the remembered one: possibly a
 * man-in-the-middle, possibly a reinstalled server. Never prompted; the user must
 * remove the old key deliberately.
 */
public class HostKeyChangedException(
    public val host: String,
    public val port: Int,
    public val keyType: String,
    public val presentedFingerprint: String,
    public val knownFingerprints: List<String>,
) : IOException(
    "HOST KEY CHANGED for $host:$port: presented $keyType $presentedFingerprint, " +
        "known ${knownFingerprints.joinToString()}",
)

/**
 * Trust on first use: a remembered matching key is accepted; an unknown host is put to
 * [prompt] and, when accepted, stored in [store]; a host that is known but presents a
 * different key throws [HostKeyChangedException] without prompting (this also covers a
 * known host that now presents another key type: we do not steer JSch's algorithm choice
 * the way OpenSSH does, so that is treated as a change too).
 */
public class TofuHostKeyVerifier(
    private val store: KnownHostsStore,
    private val prompt: HostKeyPrompt,
) : HostKeyVerifier {
    override fun verify(key: PresentedHostKey): Boolean {
        val known = store.lookup(key.hostSpec)
        if (known.any { it.keyType == key.keyType && it.blob.contentEquals(key.keyBlob) }) return true
        if (known.isNotEmpty()) {
            throw HostKeyChangedException(key.host, key.port, key.keyType, key.fingerprintSha256, known.map { it.fingerprintSha256 })
        }
        if (!prompt.confirmUnknown(key.host, key.port, key.keyType, key.fingerprintSha256)) {
            throw HostKeyRejectedException(key.host, key.port, key.keyType, key.fingerprintSha256)
        }
        store.add(key.hostSpec, StoredHostKey(key.keyType, key.keyBlob))
        return true
    }
}
