package com.zenread.data.library.txt

/**
 * Pieces shared by every EPUB this app generates (TXT import, saved web
 * articles), so that all of them follow the same reproducibility rules
 * (ARCHITECTURE §20).
 */
object EpubParts {
    /** Fixed `dcterms:modified`: the output must not depend on when it was made. */
    const val MODIFIED = "2000-01-01T00:00:00Z"

    /** `META-INF/container.xml` pointing at `OEBPS/content.opf`. */
    const val CONTAINER_XML = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
        "<container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">\n" +
        "<rootfiles>\n" +
        "<rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/>\n" +
        "</rootfiles>\n</container>\n"

    /** A name-based (version 5 layout) UUID taken from the first 16 bytes of a SHA-256. */
    fun uuidFrom(sha256: ByteArray): String {
        val b = sha256.copyOf(16)
        b[6] = ((b[6].toInt() and 0x0F) or 0x50).toByte()
        b[8] = ((b[8].toInt() and 0x3F) or 0x80).toByte()
        val hex = b.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
        return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-" +
            "${hex.substring(16, 20)}-${hex.substring(20)}"
    }

    /**
     * Escapes text for XML content or a double-quoted attribute, dropping
     * characters XML 1.0 does not allow (C0 controls other than tab and line
     * breaks, lone surrogates, U+FFFE/FFFF) as well as C1 controls and stray BOMs.
     */
    fun escapeXml(text: String): String = TxtText.escapeXml(text)
}
