package com.zenread.reader.engine

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * The PDF reading settings foliate-js asks for when it opens a PDF (`onPdfReadingSettings` in
 * `book.js`). Answering with a layout turns on its zoomable page renderer: pinch to zoom up to
 * 8×, drag to pan while zoomed, the location reported with the page's zoom. Nothing else (saved
 * zoom, panels) is stored; books without an answer keep the plain renderer.
 *
 * With 「裁掉白边」 on (docs/pdf-reflow.md §1) every page is cropped to its own content; foliate-js
 * finds the edges on a small rendering of the page. Off, every page shows whole.
 */
object PdfReading {
    const val SETTINGS_CALL = "onPdfReadingSettings"

    /** White kept around the content, as a share of the page. */
    private const val TRIM_MARGIN = 0.015

    fun settings(trimMargins: Boolean): JsonObject = buildJsonObject {
        put("enabled", trimMargins)
        put("layout", layout(trimMargins))
    }

    /** The layout for `window.setPdfReadingLayout`, which applies it to the open book. */
    fun layout(trimMargins: Boolean): JsonObject = buildJsonObject {
        put("version", 1)
        if (trimMargins) {
            putJsonObject("all") {
                put("autoCrop", true)
                put("autoMargin", TRIM_MARGIN)
            }
        }
        putJsonObject("pages") {}
    }
}
