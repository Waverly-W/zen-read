package com.zenread.feature.reader.image

import java.util.Base64

/** A decoded `data:image/…;base64,…` URL, as foliate-js sends images. */
internal class DataUrl(val mimeType: String, val bytes: ByteArray) {
    /** File extension for saving, e.g. `jpg` for `image/jpeg`. */
    val extension: String
        get() = when (val subtype = mimeType.substringAfter('/').substringBefore('+').lowercase()) {
            "jpeg", "pjpeg" -> "jpg"
            "" -> "img"
            else -> subtype.filter { it.isLetterOrDigit() }.ifEmpty { "img" }
        }

    companion object {
        /** Null unless [url] is a base64 `data:image/` URL. */
        fun parse(url: String): DataUrl? {
            if (!url.startsWith("data:image/", ignoreCase = true)) return null
            val comma = url.indexOf(',')
            if (comma < 0) return null
            val header = url.substring(5, comma).split(';')
            if (header.none { it.equals("base64", ignoreCase = true) }) return null
            val bytes = runCatching { Base64.getMimeDecoder().decode(url.substring(comma + 1)) }.getOrNull()
                ?.takeIf { it.isNotEmpty() } ?: return null
            return DataUrl(header.first().lowercase(), bytes)
        }
    }
}
