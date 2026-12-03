package com.zenread.reader.engine

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One paragraph's comment bubble: its CFI (start of the paragraph), the count, and whether it is hot. */
data class CommentBubble(val cfi: String, val count: Int, val hot: Boolean)

/**
 * Calls into `reader/src/zen-comments.js`, the app's own comment-bubble module (docs/ai-comments.md
 * §12; not foliate-js). Taps on a bubble come back as [ReaderEvent.CommentsTap].
 */
object CommentsScript {
    private const val IMPORT = "const comments = await import(location.origin + '/reader/src/zen-comments.js')"

    /** Replaces the bubbles of [section] (spine index); an empty list clears them. */
    suspend fun setCounts(controller: ReaderController, section: Int, bubbles: List<CommentBubble>) {
        val items: JsonArray = buildJsonArray {
            bubbles.forEach { b ->
                add(buildJsonObject { put("cfi", b.cfi); put("count", b.count); put("hot", b.hot) })
            }
        }
        val args = buildJsonObject {
            put("section", section)
            put("items", items)
        }
        run(controller, "comments.setCounts($args)")
    }

    suspend fun setVisible(controller: ReaderController, visible: Boolean) = run(controller, "comments.setVisible($visible)")

    suspend fun clear(controller: ReaderController) = run(controller, "comments.clear()")

    private suspend fun run(controller: ReaderController, call: String) {
        try {
            controller.evaluateAsync("$IMPORT\nreturn $call", timeoutMs = 5_000)
        } catch (_: ReaderController.ScriptException) {
            // Page not ready yet; the caller sends the state again once it is.
        }
    }
}
