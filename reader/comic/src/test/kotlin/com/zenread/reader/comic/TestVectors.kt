package com.zenread.reader.comic

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/** The vectors shared with comic-book.js (see reader/engine/src/test/js/comic-vectors.mjs). */
internal object TestVectors {
    fun load(name: String): JsonObject {
        val text = checkNotNull(javaClass.classLoader!!.getResource(name)) { "missing $name" }.readText()
        return Json.parseToJsonElement(text) as JsonObject
    }

    fun JsonElement.strings(): List<String> = jsonArray.map { it.jsonPrimitive.content }

    fun JsonObject.array(key: String): JsonArray = getValue(key).jsonArray

    fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content

    fun JsonObject.primitive(key: String): JsonPrimitive = getValue(key).jsonPrimitive
}
