package dev.ilgax.crushmobile.data

import java.io.File
import java.security.MessageDigest

/** Hex SHA-256 of the parts joined with NUL, cut to 32 characters: a safe file name for any key. */
internal fun keyHash(vararg parts: String): String =
    MessageDigest.getInstance("SHA-256").digest(parts.joinToString("\u0000").toByteArray()).joinToString("") { "%02x".format(it) }.take(32)

internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/** Writes [bytes] to a temporary file and renames it over [file], so a crash never leaves half a file. */
internal fun atomicWrite(file: File, bytes: ByteArray) {
    file.parentFile?.mkdirs()
    val tmp = File(file.parentFile, file.name + ".tmp")
    tmp.writeBytes(bytes)
    if (!tmp.renameTo(file)) {
        file.delete()
        check(tmp.renameTo(file)) { "Cannot write ${file.path}" }
    }
}
