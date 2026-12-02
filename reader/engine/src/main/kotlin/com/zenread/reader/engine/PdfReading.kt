package com.zenread.reader.engine

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * The PDF reading settings foliate-js asks for when it opens a PDF (`onPdfReadingSettings` in
 * `book.js`). Answering with a layout turns on its zoomable page renderer: pinch to zoom up to
 * 8×, drag to pan while zoomed, the location reported with the page's zoom. The layout is
 * empty and crop is off, so every page shows whole, as before. Nothing else (saved zoom,
 * panels, crop) is stored; books without an answer keep the plain renderer.
 */
object PdfReading {
    const val SETTINGS_CALL = "onPdfReadingSettings"

    val settings: JsonObject = buildJsonObject {
        put("enabled", false)
        putJsonObject("layout") {
            put("version", 1)
            putJsonObject("pages") {}
        }
    }
}
