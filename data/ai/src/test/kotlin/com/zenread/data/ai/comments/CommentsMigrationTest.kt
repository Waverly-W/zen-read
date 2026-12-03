package com.zenread.data.ai.comments

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** `ai_comments.db` v1 (0.10.x) opens as the current version with the reader's likes and hides kept and clocked. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CommentsMigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun v1MigratesAndOldMarksGetAClock() {
        val file = File(context.cacheDir, "migrate-${System.nanoTime()}.db")
        val schema = Json.parseToJsonElement(File("schemas/com.zenread.data.ai.comments.CommentsDatabase/1.json").readText())
            .jsonObject.getValue("database").jsonObject
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            for (entity in schema.getValue("entities").jsonArray) {
                val e = entity.jsonObject
                val table = e.getValue("tableName").jsonPrimitive.content
                db.execSQL(e.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                e["indices"]?.jsonArray?.forEach { index ->
                    db.execSQL(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                }
            }
            schema.getValue("setupQueries").jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
            db.version = schema.getValue("version").jsonPrimitive.int
            for ((id, liked, hidden) in listOf(Triple("liked", 1, 0), Triple("hidden", 0, 1), Triple("plain", 0, 0))) {
                db.execSQL(
                    "INSERT INTO comment (id, fileHash, section, paragraph, paragraphCfi, start, `end`, sentence, sentenceHash, authorId, nick, " +
                        "level, avatarSeed, text, type, likes, liked, filler, hidden, fraction, version, createdAt) " +
                        "VALUES ('$id', 'h', 0, 0, 'c', 0, 1, 's', 1, 3, 'n', 1, 1, 't', 'comment', 5, $liked, 0, $hidden, 0.1, 0, 777)",
                )
            }
            db.execSQL("INSERT INTO chapter_state (fileHash, section, status, title, summary, chars, topMean, version, comments, inputTokens, cachedTokens, outputTokens, updatedAt) VALUES ('h', 0, 'done', '', '', 1, 0, 0, 3, 0, 0, 0, 1)")
        }

        val room = Room.databaseBuilder(context, CommentsDatabase::class.java, file.absolutePath).allowMainThreadQueries().build()
        try {
            val dao = room.dao()
            val rows = runBlocking { dao.generatedComments("h", 0) }.associateBy { it.id }
            assertEquals(777L, rows.getValue("liked").markedAt)
            assertEquals(777L, rows.getValue("hidden").markedAt)
            assertEquals(0L, rows.getValue("plain").markedAt)
            assertFalse(runBlocking { dao.chapter("h", 0) }!!.remote)
            assertEquals(2, runBlocking { dao.markedComments() }.size)
            assertTrue(runBlocking { dao.personas() }.isEmpty())
        } finally {
            room.close()
            file.delete()
        }
    }
}
