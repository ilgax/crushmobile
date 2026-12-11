package dev.ilgax.crushmobile.transport

import com.jcraft.jsch.JSch

/**
 * JSch picks its crypto classes with `JavaVersion.getVersion()` (multi-release jar). Android does
 * not support multi-release jars, so it always gets the Java 8 choices: the `bc` (BouncyCastle
 * lightweight API) classes for Ed25519/Ed448, XDH and ML-KEM. JVM tests would otherwise pick the
 * `jce` classes. This sets those Java 8 choices explicitly so the JVM and the phone take the same
 * path. No JCA "BC" provider is registered (the lightweight API needs none).
 */
internal object JschConfig {
    private val bcEntries = mapOf(
        "xdh" to "com.jcraft.jsch.bc.XDH",
        "keypairgen.eddsa" to "com.jcraft.jsch.bc.KeyPairGenEdDSA",
        "ssh-ed25519" to "com.jcraft.jsch.bc.SignatureEd25519",
        "ssh-ed448" to "com.jcraft.jsch.bc.SignatureEd448",
        "mlkem768" to "com.jcraft.jsch.bc.MLKEM768",
        "mlkem1024" to "com.jcraft.jsch.bc.MLKEM1024",
    )

    private val installed: Unit by lazy { bcEntries.forEach { (k, v) -> JSch.setConfig(k, v) } }

    fun ensureInstalled() = installed
}
