package com.zenread.reader.engine

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** What a page shows, for how long auto reading stays on it (docs/auto-read.md). */
data class PageContent(
    val text: String,
    val images: Int,
    /** Pages of fixed layout, whose text says little about how long they take. */
    val fixedLayout: Boolean = false,
) {
    companion object {
        fun parse(element: JsonElement?): PageContent? {
            val json = element as? JsonObject ?: return null
            return PageContent(
                text = json.string("text").orEmpty(),
                images = (json.int("images") ?: 0).coerceAtLeast(0),
                fixedLayout = (json["fixed"] as? JsonPrimitive)?.booleanOrNull == true,
            )
        }
    }
}

/** What auto reading asks the page; scrolling itself is [ReaderController.setAutoScroll]. */
object AutoReadScript {
    /** Text and pictures on the visible page, or null when the page cannot say. */
    suspend fun page(controller: ReaderController): PageContent? = try {
        PageContent.parse(controller.evaluateAsync(PAGE, timeoutMs = 5_000))
    } catch (_: ReaderController.ScriptException) {
        null
    }

    /** Whether a footnote popup covers the page; foliate-js only reports that one was closed. */
    suspend fun footnoteOpen(controller: ReaderController): Boolean = try {
        val open = controller.evaluateAsync("return window.isFootNoteOpen?.() === true", timeoutMs = 5_000)
        (open as? JsonPrimitive)?.booleanOrNull == true
    } catch (_: ReaderController.ScriptException) {
        false
    }

    private const val PAGE = """
        const view = reader.view
        if (view.isFixedLayout) return { fixed: true }
        const range = view.lastLocation?.range
        const doc = range?.startContainer?.ownerDocument
        const images = [...doc?.querySelectorAll('img, image') ?? []].filter(e => range.intersectsNode(e)).length
        return { text: range?.toString() ?? '', images }
    """
}
