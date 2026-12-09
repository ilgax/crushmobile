package dev.ilgax.crushmobile.transport

import java.io.ByteArrayOutputStream

/** SSH wire `string`: uint32 length, then the bytes (RFC 4251). */
internal fun ByteArrayOutputStream.writeString(b: ByteArray) {
    write(b.size ushr 24); write(b.size ushr 16); write(b.size ushr 8); write(b.size)
    write(b)
}
