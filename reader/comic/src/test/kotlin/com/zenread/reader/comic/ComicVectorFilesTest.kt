package com.zenread.reader.comic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** The Kotlin and JS copies of the shared vectors must not drift apart. */
class ComicVectorFilesTest {
    @Test
    fun copiesMatch() {
        // Gradle runs unit tests with the module directory as the working directory.
        for (name in listOf("comic-page-order.json", "comic-locations.json", "zipjs-cp437.json")) {
            val kotlin = File("src/test/resources/$name").readText()
            val js = File("../engine/src/test/resources/$name").readText()
            assertEquals("$name differs between reader/comic and reader/engine", js, kotlin)
        }
    }
}
