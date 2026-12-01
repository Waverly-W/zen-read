package com.zenread.reader.engine

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * Where the reader is in a reflowable book, in foliate-js section bytes (markup included):
 * section [index] (0-based) of [sectionBytes], with [sectionLeft] bytes left in it and
 * [totalLeft] of [totalBytes] left in the book. See docs/reading-aids.md §1.1.
 */
data class BookPosition(
    val index: Int,
    val sectionBytes: Double,
    val sectionLeft: Double,
    val totalLeft: Double,
    val totalBytes: Double,
) {
    /** Bytes from the start of the book to the top of the page. */
    val offset: Double get() = totalBytes - totalLeft

    companion object {
        /** Parses `zen-reading-aids.js` `position()`; null for anything malformed. */
        fun parse(element: JsonElement?): BookPosition? {
            val json = element as? JsonObject ?: return null
            fun number(key: String) = (json[key] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
                ?.takeIf { it.isFinite() && it >= 0 }
            val position = BookPosition(
                index = (json["index"] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 } ?: return null,
                sectionBytes = number("sectionBytes") ?: return null,
                sectionLeft = number("sectionLeft") ?: return null,
                totalLeft = number("totalLeft") ?: return null,
                totalBytes = number("totalBytes")?.takeIf { it > 0 } ?: return null,
            )
            return position.takeIf { it.totalLeft <= it.totalBytes + 1 && it.sectionLeft <= it.totalLeft + 1 }
        }
    }
}

/** Calls into `reader/src/zen-reading-aids.js`, the app's own reading-aids module (not foliate-js). */
object ReadingAidsScript {
    private const val IMPORT = "const aids = await import(location.origin + '/reader/src/zen-reading-aids.js')"

    /** The current [BookPosition], or null (fixed layout, page not ready, no section sizes). */
    suspend fun position(controller: ReaderController): BookPosition? = try {
        BookPosition.parse(controller.evaluateAsync("$IMPORT\nreturn aids.position()", timeoutMs = 5_000))
    } catch (_: ReaderController.ScriptException) {
        null
    }

    /**
     * Focus mode: dims every paragraph but the current one, which is the one in the middle of the
     * screen when scrolling, or the one being read aloud while [listening].
     */
    suspend fun setFocus(controller: ReaderController, enabled: Boolean, listening: Boolean) {
        val options = buildJsonObject {
            put("enabled", enabled)
            put("listening", listening)
        }
        try {
            controller.evaluateAsync("$IMPORT\nreturn aids.setFocus($options)", timeoutMs = 5_000)
        } catch (_: ReaderController.ScriptException) {
            // Page not ready yet; the next call (on ready) applies it.
        }
    }
}
