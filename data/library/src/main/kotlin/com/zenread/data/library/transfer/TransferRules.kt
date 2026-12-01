package com.zenread.data.library.transfer

import com.zenread.core.model.BookFormat
import com.zenread.data.library.txt.TxtToEpub
import com.zenread.reader.comic.ComicArchiveRepacker
import java.security.MessageDigest
import java.security.SecureRandom

/** Rules shared by the Wi-Fi transfer server and its page (ARCHITECTURE.md §23). */
object TransferRules {
    /** Largest accepted file. */
    const val MAX_FILE_BYTES: Long = 500L * 1024 * 1024

    /** Extensions [com.zenread.data.library.BookImporter] accepts, lower case, without the dot. */
    val extensions: List<String> =
        BookFormat.entries.flatMap { it.extensions.toList() } + "txt" + ComicArchiveRepacker.EXTENSIONS

    fun isSupported(fileName: String): Boolean =
        BookFormat.fromFileName(fileName) != null || TxtToEpub.isTxt(fileName) ||
            ComicArchiveRepacker.isRepackable(fileName)

    /** Lower-case letters and digits without the look-alikes 0/o, 1/l/i. */
    private const val TOKEN_ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789"
    const val TOKEN_LENGTH = 8

    /**
     * A random path token, typed by hand on the computer, so it is short: 8 characters from a
     * 31-letter alphabet is about 40 bits. The server delays every wrong guess and caps parallel
     * connections, which keeps guessing far slower than the few minutes a session is open.
     */
    fun newToken(random: SecureRandom = SecureRandom()): String =
        String(CharArray(TOKEN_LENGTH) { TOKEN_ALPHABET[random.nextInt(TOKEN_ALPHABET.length)] })

    /** Compares in constant time, so response timing does not leak how much of a guess was right. */
    fun tokenMatches(expected: String, candidate: String?): Boolean {
        if (candidate == null) return false
        return MessageDigest.isEqual(expected.toByteArray(), candidate.toByteArray())
    }

    /**
     * Splits `/<token>/<rest>` into the token and the rest (`""` for `/<token>`, `"/"` for
     * `/<token>/`). Returns null for anything else.
     */
    fun splitPath(path: String): Pair<String, String>? {
        if (!path.startsWith('/')) return null
        val slash = path.indexOf('/', 1)
        return if (slash < 0) path.substring(1) to "" else path.substring(1, slash) to path.substring(slash)
    }

    private const val MAX_NAME_LENGTH = 120

    /**
     * A safe file name for the received file: only the last path segment, no control or
     * reserved characters, no leading dots, at most [MAX_NAME_LENGTH] characters with the
     * extension kept. Falls back to `book`.
     */
    fun sanitizeFileName(raw: String): String {
        val last = raw.substringAfterLast('/').substringAfterLast('\\')
        val cleaned = buildString {
            for (c in last) {
                when {
                    c.code < 0x20 || c.code in 0x7f..0x9f -> Unit
                    c in "<>:\"|?*" -> append('_')
                    // Bidi controls can disguise an extension ("book" + U+202E + "txt.exe").
                    c.code in 0x202a..0x202e || c.code in 0x2066..0x2069 || c.code == 0x200e || c.code == 0x200f -> Unit
                    else -> append(c)
                }
            }
        }.trim().trimStart('.').trimEnd('.', ' ').trim()
        if (cleaned.isEmpty()) return "book"
        if (cleaned.length <= MAX_NAME_LENGTH) return cleaned
        val dot = cleaned.lastIndexOf('.')
        val ext = if (dot > 0 && cleaned.length - dot <= 10) cleaned.substring(dot) else ""
        var base = cleaned.substring(0, MAX_NAME_LENGTH - ext.length)
        // Do not cut a surrogate pair in half.
        if (base.isNotEmpty() && base.last().isHighSurrogate()) base = base.dropLast(1)
        return base.trimEnd() + ext
    }
}
