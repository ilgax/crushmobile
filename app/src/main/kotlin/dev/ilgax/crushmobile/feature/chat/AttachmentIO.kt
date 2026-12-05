package dev.ilgax.crushmobile.feature.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.ilgax.crushmobile.domain.chat.AttachmentRules
import dev.ilgax.crushmobile.domain.chat.PendingAttachment
import java.io.ByteArrayOutputStream
import java.io.File

/** Reads what the user picked into [PendingAttachment]s (D53). Blocking: call it off the main thread. */
internal object AttachmentIO {
    class Failure(message: String) : Exception(message)

    fun read(ctx: Context, uri: Uri, id: Long): PendingAttachment {
        val cr = ctx.contentResolver
        val limit = AttachmentRules.MAX_BYTES
        val raw = try {
            cr.openInputStream(uri)?.use { it.readNBytes((limit * 2 + 1).toInt()) } ?: throw Failure("Could not open the file")
        } catch (e: java.io.IOException) {
            throw Failure("Could not read the file")
        }
        var name = cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "attachment"
        var mime = cr.getType(uri)?.takeIf { it != "application/octet-stream" }
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: sniff(raw)
        var bytes = raw
        if (mime.startsWith("image/")) {
            val (b, m, n) = normalizeImage(raw, mime, name)
            bytes = b; mime = m; name = n
        }
        if (bytes.size > limit) throw Failure("File too large, max 5MB")
        return PendingAttachment(id, name, mime, bytes)
    }

    /** Go's `http.DetectContentType` in spirit: text when the head holds no NUL byte. */
    fun sniff(bytes: ByteArray): String {
        val head = bytes.copyOf(minOf(512, bytes.size))
        return if (head.none { it == 0.toByte() }) "text/plain; charset=utf-8" else "application/octet-stream"
    }

    /**
     * The TUI takes JPEG and PNG only, within 5 MB. A phone photo is often larger or a HEIC or WebP, so such an image is
     * decoded and re-encoded as a JPEG that fits (a deliberate deviation, D53); a small JPEG or PNG goes out untouched.
     */
    private fun normalizeImage(raw: ByteArray, mime: String, name: String): Triple<ByteArray, String, String> {
        val ok = mime == "image/png" || mime == "image/jpeg"
        if (ok && raw.size <= AttachmentRules.MAX_BYTES) return Triple(raw, mime, name)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        if (bounds.outWidth <= 0) throw Failure("This image cannot be read")
        var sample = 1
        while (bounds.outWidth / sample > 4096 || bounds.outHeight / sample > 4096) sample *= 2
        var bmp: Bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw Failure("This image cannot be read")
        var quality = 90
        while (true) {
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
            if (out.size() <= AttachmentRules.MAX_BYTES) {
                val base = name.substringBeforeLast('.', name)
                return Triple(out.toByteArray(), "image/jpeg", "$base.jpg")
            }
            if (quality > 60) quality -= 10 else bmp = Bitmap.createScaledBitmap(bmp, bmp.width * 3 / 4, bmp.height * 3 / 4, true)
        }
    }

    /** A fresh file in the cache for the camera to write to, and the content URI to hand it. */
    fun cameraTarget(ctx: Context): Pair<File, Uri> {
        val dir = File(ctx.cacheDir, "camera").also { it.mkdirs() }
        dir.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 3_600_000) it.delete() }
        val f = File(dir, "IMG_${System.currentTimeMillis()}.jpg")
        return f to androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
    }
}

/** Decodes base64 image data to at most about [maxPx] on its long side; null when it is not a readable image. */
internal fun decodeImage(base64: String, maxPx: Int): ImageBitmap? = try {
    val bytes = Base64.decode(base64, Base64.DEFAULT)
    decodeImage(bytes, maxPx)
} catch (_: IllegalArgumentException) {
    null
}

internal fun decodeImage(bytes: ByteArray, maxPx: Int): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
}
