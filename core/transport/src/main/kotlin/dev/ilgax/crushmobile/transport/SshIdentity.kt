package dev.ilgax.crushmobile.transport

import com.jcraft.jsch.Identity
import com.jcraft.jsch.JSch
import java.nio.file.Files
import java.nio.file.Path

/**
 * Source of the client's private key. Implementations register themselves with
 * a [JSch] instance; the Android Keystore implementation (later) will wrap a
 * hardware-backed key in a custom [Identity].
 */
public fun interface SshIdentity {
    public fun register(jsch: JSch)
}

/** Private key held in a file or in memory (OpenSSH or PEM format). */
public class FileKeyIdentity(
    private val name: String,
    private val privateKey: ByteArray,
    private val passphrase: ByteArray? = null,
) : SshIdentity {
    public constructor(path: Path, passphrase: ByteArray? = null) :
        this(path.fileName.toString(), Files.readAllBytes(path), passphrase)

    override fun register(jsch: JSch) {
        jsch.addIdentity(name, privateKey, null, passphrase)
    }
}

/** Plug-in point for custom keys, e.g. an Android Keystore backed [Identity]. */
public class CustomIdentity(private val identity: Identity) : SshIdentity {
    override fun register(jsch: JSch) {
        jsch.addIdentity(identity, null)
    }
}
