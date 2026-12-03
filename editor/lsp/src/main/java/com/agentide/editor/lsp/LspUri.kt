package com.agentide.editor.lsp

/**
 * File-URI canonicalisation (v0.23.13).
 *
 * Ko (2026-12-03): the language server runs but no error ever
 * shows — in ANY file, ANY language ("အကုန်လံုးပဲ"). The
 * diagnostics lookup is keyed by URI: `openDocument` sends
 * didOpen with [LspManager.uriFor], and `diagnosticsFor` looks
 * the published diagnostics up under the same URI. That only
 * works when the URI the server echoes is byte-identical to the
 * one we sent — and it is not, whenever a path segment needs
 * encoding. `uriFor` used to send the raw path
 * (`file:///work/My Project/src/main.py`), while a real server
 * normalises URIs per RFC 3986 / vscode-uri and echoes
 * `file:///work/My%20Project/src/main.py` in
 * `publishDiagnostics`. The map lookup then misses forever and
 * the editor shows nothing — silently, in every file, for every
 * server. The same gap hid in `hostPathForUri` (go-to-definition
 * targets with an encoded URI never mapped back).
 *
 * Every URI crossing the client/server boundary now goes through
 * [normalizeFileUri], so the sent URI, the echoed URI and the
 * lookup key are always the same canonical spelling: decode any
 * `%XX` first, then encode exactly the characters that need it.
 */
fun normalizeFileUri(uri: String): String {
    val path = uri.removePrefix("file://").removePrefix("file:")
    return "file://" + encodeUriPath(decodeUriPath(path))
}

/** Percent-decodes a URI path (`%20` → space). `+` stays a plus: it is literal in a path. */
fun decodeUriPath(path: String): String {
    if ('%' !in path) return path
    val bytes = ArrayList<Byte>(path.length)
    var i = 0
    while (i < path.length) {
        val c = path[i]
        if (c == '%' && i + 2 < path.length) {
            val hi = path[i + 1].digitToIntOrNull(16)
            val lo = path[i + 2].digitToIntOrNull(16)
            if (hi != null && lo != null) {
                bytes += ((hi shl 4) or lo).toByte()
                i += 3
                continue
            }
        }
        // Raw char: append its UTF-8 bytes so decoding stays
        // byte-exact (walk by code point, not by UTF-16 unit,
        // so a non-BMP character is not split in half).
        val codePoint = path.codePointAt(i)
        String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8).forEach { bytes += it }
        i += Character.charCount(codePoint)
    }
    return bytes.toByteArray().toString(Charsets.UTF_8)
}

/** Percent-encodes a decoded URI path. Kept literal are `/` and the
 * characters a server (vscode-uri) also leaves alone in a path —
 * unreserved plus sub-delims and `:@` — so our spelling matches
 * the echoed one. Everything else (space, `%`, `#`, `?`, controls,
 * non-ASCII, …) is percent-encoded. */
fun encodeUriPath(path: String): String {
    val out = StringBuilder(path.length)
    for (byte in path.toByteArray(Charsets.UTF_8)) {
        val c = byte.toInt().toChar()
        val keep = byte >= 0 && (c.isLetterOrDigit() || c == '-' || c == '_' || c == '.' || c == '~' ||
            c == '!' || c == '$' || c == '&' || c == '\'' || c == '(' || c == ')' || c == '*' ||
            c == '+' || c == ',' || c == ';' || c == '=' || c == ':' || c == '@' || c == '/')
        if (keep) {
            out.append(c)
        } else {
            out.append('%')
            out.append(HEX_DIGITS[(byte.toInt() shr 4) and 0xF])
            out.append(HEX_DIGITS[byte.toInt() and 0xF])
        }
    }
    return out.toString()
}

private val HEX_DIGITS = "0123456789ABCDEF".toCharArray()
