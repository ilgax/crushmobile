package dev.ilgax.crushmobile.domain.mention

/**
 * Port of Go's `net/http.DetectContentType` (`sniff.go`), which the TUI uses on the first 512 bytes of a mentioned file
 * (`mimeOf`): the WHATWG MIME sniffing signatures, ending in `text/plain` for a file without control bytes.
 */
public object DetectContentType {
    private const val SNIFF_LEN = 512
    private const val OCTET = "application/octet-stream"

    private fun isWs(b: Int) = b == 0x09 || b == 0x0A || b == 0x0C || b == 0x0D || b == 0x20

    private fun bytes(s: String): IntArray = IntArray(s.length) { s[it].code }

    private sealed interface Sig { fun match(d: ByteArray, firstNonWs: Int): String }

    private class Exact(sig: String, val ct: String) : Sig {
        val sig = bytes(sig)
        override fun match(d: ByteArray, firstNonWs: Int): String {
            if (d.size < sig.size) return ""
            for (i in sig.indices) if ((d[i].toInt() and 0xFF) != sig[i]) return ""
            return ct
        }
    }

    private class Masked(mask: String, pat: String, val ct: String, val skipWs: Boolean = false) : Sig {
        val mask = bytes(mask)
        val pat = bytes(pat)
        override fun match(d: ByteArray, firstNonWs: Int): String {
            val data = if (skipWs) d.copyOfRange(firstNonWs, d.size) else d
            if (pat.size != mask.size) return ""
            if (data.size < pat.size) return ""
            for (i in pat.indices) if (((data[i].toInt() and 0xFF) and mask[i]) != pat[i]) return ""
            return ct
        }
    }

    private class Html(h: String) : Sig {
        val h = bytes(h)
        override fun match(d: ByteArray, firstNonWs: Int): String {
            val data = d.copyOfRange(firstNonWs, d.size)
            if (data.size < h.size + 1) return ""
            for (i in h.indices) {
                var db = data[i].toInt() and 0xFF
                if (h[i] in 'A'.code..'Z'.code) db = db and 0xDF
                if (h[i] != db) return ""
            }
            val tt = data[h.size].toInt() and 0xFF
            if (tt != ' '.code && tt != '>'.code) return ""
            return "text/html; charset=utf-8"
        }
    }

    private object Mp4 : Sig {
        override fun match(d: ByteArray, firstNonWs: Int): String {
            if (d.size < 12) return ""
            val boxSize = ((d[0].toLong() and 0xFF) shl 24) or ((d[1].toLong() and 0xFF) shl 16) or ((d[2].toLong() and 0xFF) shl 8) or (d[3].toLong() and 0xFF)
            if (d.size < boxSize || boxSize % 4 != 0L) return ""
            if (String(d, 4, 4, Charsets.ISO_8859_1) != "ftyp") return ""
            var st = 8
            while (st < boxSize) {
                if (st == 12) { st += 4; continue }
                if (String(d, st, 3, Charsets.ISO_8859_1) == "mp4") return "video/mp4"
                st += 4
            }
            return ""
        }
    }

    private object Text : Sig {
        override fun match(d: ByteArray, firstNonWs: Int): String {
            for (i in firstNonWs until d.size) {
                val b = d[i].toInt() and 0xFF
                if (b <= 0x08 || b == 0x0B || b in 0x0E..0x1A || b in 0x1C..0x1F) return ""
            }
            return "text/plain; charset=utf-8"
        }
    }

    private val ff = "ÿ"
    private val z = "\u0000"

    private val signatures: List<Sig> = listOf(
        Html("<!DOCTYPE HTML"), Html("<HTML"), Html("<HEAD"), Html("<SCRIPT"), Html("<IFRAME"), Html("<H1"), Html("<DIV"),
        Html("<FONT"), Html("<TABLE"), Html("<A"), Html("<STYLE"), Html("<TITLE"), Html("<B"), Html("<BODY"), Html("<BR"),
        Html("<P"), Html("<!--"),
        Masked(ff.repeat(5), "<?xml", "text/xml; charset=utf-8", skipWs = true),
        Exact("%PDF-", "application/pdf"),
        Exact("%!PS-Adobe-", "application/postscript"),
        // UTF BOMs.
        Masked("$ff$ff$z$z", "þÿ$z$z", "text/plain; charset=utf-16be"),
        Masked("$ff$ff$z$z", "ÿþ$z$z", "text/plain; charset=utf-16le"),
        Masked("$ff$ff$ff$z", "ï»¿$z", "text/plain; charset=utf-8"),
        // Images.
        Exact("$z$z\u0001$z", "image/x-icon"),
        Exact("$z$z\u0002$z", "image/x-icon"),
        Exact("BM", "image/bmp"),
        Exact("GIF87a", "image/gif"),
        Exact("GIF89a", "image/gif"),
        Masked("$ff$ff$ff$ff$z$z$z$z$ff$ff$ff$ff$ff$ff", "RIFF$z$z$z${z}WEBPVP", "image/webp"),
        Exact("\u0089PNG\r\n\u001A\n", "image/png"),
        Exact("ÿØÿ", "image/jpeg"),
        // Audio and video.
        Masked("$ff$ff$ff$ff$z$z$z$z$ff$ff$ff$ff", "FORM$z$z$z${z}AIFF", "audio/aiff"),
        Masked("$ff$ff$ff", "ID3", "audio/mpeg"),
        Masked(ff.repeat(5), "OggS$z", "application/ogg"),
        Masked(ff.repeat(8), "MThd$z$z$z\u0006", "audio/midi"),
        Masked("$ff$ff$ff$ff$z$z$z$z$ff$ff$ff$ff", "RIFF$z$z$z${z}AVI ", "video/avi"),
        Masked("$ff$ff$ff$ff$z$z$z$z$ff$ff$ff$ff", "RIFF$z$z$z${z}WAVE", "audio/wave"),
        Mp4,
        Exact("\u001AEß£", "video/webm"),
        // Fonts.
        Masked(z.repeat(34) + ff + ff, z.repeat(34) + "LP", "application/vnd.ms-fontobject"),
        Exact("$z\u0001$z$z", "font/ttf"),
        Exact("OTTO", "font/otf"),
        Exact("ttcf", "font/collection"),
        Exact("wOFF", "font/woff"),
        Exact("wOF2", "font/woff2"),
        // Archives.
        Exact("\u001F\u008B\u0008", "application/x-gzip"),
        Exact("PK\u0003\u0004", "application/zip"),
        Exact("Rar!\u001A\u0007$z", "application/x-rar-compressed"),
        Exact("Rar!\u001A\u0007\u0001$z", "application/x-rar-compressed"),
        Exact("${z}asm", "application/wasm"),
        Text,
    )

    /** The MIME type of [data], looking at its first 512 bytes. */
    public fun of(data: ByteArray): String {
        val d = if (data.size > SNIFF_LEN) data.copyOfRange(0, SNIFF_LEN) else data
        var firstNonWs = 0
        while (firstNonWs < d.size && isWs(d[firstNonWs].toInt() and 0xFF)) firstNonWs++
        for (sig in signatures) {
            val ct = sig.match(d, firstNonWs)
            if (ct.isNotEmpty()) return ct
        }
        return OCTET
    }
}
