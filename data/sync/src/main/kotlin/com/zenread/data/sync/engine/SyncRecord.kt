package com.zenread.data.sync.engine

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * One synced row, identified by [kind] + [id]. Rows are merged last-writer-wins on
 * [updatedAt] (epoch millis on the writing device), see [SyncMerge].
 *
 * Kinds this version understands are listed in [RecordKind]; records of other kinds (from a
 * newer app version) are kept and merged generically but never applied locally.
 */
@Serializable
data class SyncRecord(
    val kind: String,
    val id: String,
    val updatedAt: Long,
    /** Id of the device that wrote this version; breaks ties between equal clocks. */
    val device: String = "",
    val deleted: Boolean = false,
    /** Row content; absent on tombstones. */
    val data: JsonObject? = null,
) {
    val key: String get() = "$kind/$id"
}

object RecordKind {
    /** id = SHA-256 of the book file; data = [BookData]. */
    const val BOOK = "book"

    /** id = SHA-256 of the book file; data = [ProgressData]. Never a tombstone. */
    const val PROGRESS = "progress"

    /** id = annotation UUID; data = [AnnotationData]. Deletion always wins. */
    const val ANNOTATION = "annotation"

    /** id = group UUID; data = [GroupData]. Added in app 0.5. */
    const val GROUP = "group"

    /**
     * id = SHA-256 of the book file; data = [BookGroupData]: which group the book is in. Kept
     * apart from [BOOK] so that older versions, which re-encode book data through [BookData]
     * and would drop an unknown field, pass it through untouched. Never a tombstone.
     */
    const val BOOK_GROUP = "bookgroup"

    /** id = SHA-256 of the book file; data = [BookHiddenData]. Same reasoning as [BOOK_GROUP]. Never a tombstone. */
    const val BOOK_HIDDEN = "bookhidden"

    /**
     * id = annotation UUID; data = [AnnotationTagsData]: the annotation's whole tag set, last
     * writer wins, clock = `annotations.tags_updated_at`. Kept apart from [ANNOTATION] for the
     * same reason as [BOOK_GROUP]: older versions re-encode annotation data through
     * [AnnotationData] and would drop a `tags` field. Never a tombstone; a set for an
     * annotation that no longer exists is simply not applied. Added with schema v8.
     */
    const val ANNOTATION_TAGS = "annotationtags"

    /**
     * id = group UUID; data = [GroupParentData]: the folder the group sits in, clock =
     * `book_groups.parent_updated_at`. Kept apart from [GROUP] for the same reason as
     * [BOOK_GROUP] (older versions re-encode [GroupData] and would drop a `parent` field); they
     * show nested folders flat. Never a tombstone; one for a group that does not exist is not
     * applied. Added with schema v10.
     */
    const val GROUP_PARENT = "groupparent"

    /**
     * id = SHA-256 of a book file that was replaced; data = [BookReplacedData]: the chapters of a
     * TXT were redone, clock = `book_replacements.updated_at` (docs/txt-chapters.md §5). Goes with
     * a tombstone of the old [BOOK] and a new one, which is all that older versions see. Never a
     * tombstone. Added with schema v13.
     */
    const val BOOK_REPLACED = "bookreplaced"

    val KNOWN = setOf(BOOK, PROGRESS, ANNOTATION, GROUP, BOOK_GROUP, BOOK_HIDDEN, ANNOTATION_TAGS, GROUP_PARENT, BOOK_REPLACED)
}

@Serializable
data class BookData(
    val title: String,
    val author: String,
    /** `BookFormat` name, e.g. `EPUB`; the remote file is `books/<id>.<primary extension>`. */
    val format: String,
    val createdAt: Long,
)

@Serializable
data class GroupData(val name: String, val createdAt: Long)

@Serializable
data class BookGroupData(
    /** Group UUID; null when the book is in no group. */
    val group: String? = null,
)

@Serializable
data class GroupParentData(
    /** Parent group UUID; null at the top level. */
    val parent: String? = null,
)

@Serializable
data class BookHiddenData(val hidden: Boolean = false)

@Serializable
data class BookReplacedData(
    /** SHA-256 of the new file. */
    val by: String,
    /** How the lines of the text are spread over the files of the old and the new EPUB (`TxtLayout`). */
    val from: String,
    val to: String,
)

@Serializable
data class ProgressData(
    /** Point CFI of the reading position. */
    val location: String,
    /** 0–1. */
    val progress: Float,
)

@Serializable
data class AnnotationData(
    /** Book id (file SHA-256). */
    val book: String,
    /** `AnnotationType` name. */
    val type: String,
    val cfi: String,
    val text: String,
    val chapter: String,
    /** RRGGBB. */
    val color: String,
    val note: String? = null,
    val position: Float,
    val createdAt: Long,
)

@Serializable
data class AnnotationTagsData(
    /** Tag names, sorted (natural order); empty when every tag was removed. */
    val tags: List<String> = emptyList(),
)

/** JSON settings for the remote format: stable, compact, tolerant of unknown fields. */
val SyncJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

internal fun <T> T.toJsonObject(serializer: KSerializer<T>): JsonObject =
    SyncJson.encodeToJsonElement(serializer, this).jsonObject

internal fun <T> JsonObject.decodeOrNull(serializer: KSerializer<T>): T? =
    runCatching { SyncJson.decodeFromJsonElement(serializer, this) }.getOrNull()

/** Deterministic JSON text with object keys sorted, for tie-breaks and content comparison. */
internal fun JsonElement.canonical(): String = when (this) {
    is JsonObject -> entries.sortedBy { it.key }
        .joinToString(",", "{", "}") { JsonPrimitive(it.key).toString() + ":" + it.value.canonical() }
    is JsonArray -> joinToString(",", "[", "]") { it.canonical() }
    else -> toString()
}

/**
 * Re-encodes the data of known kinds through their typed form, so equal content compares
 * equal no matter how another device formatted it. Unknown kinds pass through unchanged.
 */
internal fun SyncRecord.normalized(): SyncRecord {
    val data = data ?: return this
    val typed = when (kind) {
        RecordKind.BOOK -> data.decodeOrNull(BookData.serializer())?.toJsonObject(BookData.serializer())
        RecordKind.PROGRESS -> data.decodeOrNull(ProgressData.serializer())?.toJsonObject(ProgressData.serializer())
        RecordKind.ANNOTATION -> data.decodeOrNull(AnnotationData.serializer())?.toJsonObject(AnnotationData.serializer())
        RecordKind.GROUP -> data.decodeOrNull(GroupData.serializer())?.toJsonObject(GroupData.serializer())
        RecordKind.BOOK_GROUP -> data.decodeOrNull(BookGroupData.serializer())?.toJsonObject(BookGroupData.serializer())
        RecordKind.BOOK_HIDDEN -> data.decodeOrNull(BookHiddenData.serializer())?.toJsonObject(BookHiddenData.serializer())
        RecordKind.BOOK_REPLACED -> data.decodeOrNull(BookReplacedData.serializer())?.toJsonObject(BookReplacedData.serializer())
        RecordKind.GROUP_PARENT -> data.decodeOrNull(GroupParentData.serializer())?.toJsonObject(GroupParentData.serializer())
        RecordKind.ANNOTATION_TAGS -> data.decodeOrNull(AnnotationTagsData.serializer())
            ?.let { AnnotationTagsData(it.tags.sorted()) }?.toJsonObject(AnnotationTagsData.serializer())
        else -> data
    }
    return if (typed == null || typed == data) this else copy(data = typed)
}
