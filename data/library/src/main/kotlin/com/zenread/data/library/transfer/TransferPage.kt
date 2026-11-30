package com.zenread.data.library.transfer

/** Fills the placeholders of the bundled page `assets/transfer/index.html`. */
object TransferPage {
    const val ASSET_PATH = "transfer/index.html"

    fun render(
        template: String,
        maxBytes: Long = TransferRules.MAX_FILE_BYTES,
        extensions: List<String> = TransferRules.extensions,
    ): ByteArray {
        // Extensions are fixed lower-case ASCII, so a plain JSON array is safe inside <script>.
        require(extensions.all { ext -> ext.all { it in 'a'..'z' || it in '0'..'9' } })
        val array = extensions.joinToString(",", "[", "]") { "\"$it\"" }
        return template
            .replace("{{MAX_BYTES}}", maxBytes.toString())
            .replace("{{EXTENSIONS}}", array)
            .toByteArray(Charsets.UTF_8)
    }
}
