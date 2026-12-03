package com.zenread.data.ai.comments

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The files 书友圈 keeps in the sync folder (docs/ai-comments.md §16), one directory per book:
 *
 * ```
 * ZenRead/v1/comments/<book sha256>/
 *   p0.json        generated chapters of sections 0–15 with their comments
 *   p1.json        sections 16–31, …
 *   memory.json    the rolling story memory, so another device can go on generating
 * ```
 *
 * Every file carries the book's [epoch] (`castVersion`, raised by 「清除已生成」): files of an
 * older epoch are stale and get replaced. Pure; the merge rules are unit-tested.
 */
object CommentPacks {
    const val FORMAT = "zenread-comments"
    const val VERSION = 1
    const val SECTIONS_PER_PACK = 16
    const val MEMORY = "memory.json"

    private val PACK = Regex("^p(\\d{1,5})\\.json$")

    val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }

    fun packOf(section: Int) = section / SECTIONS_PER_PACK

    fun fileName(pack: Int) = "p$pack.json"

    /** The pack number of a file name, or null for other files. */
    fun packNumber(name: String): Int? = PACK.matchEntire(name)?.groupValues?.get(1)?.toIntOrNull()

    fun sections(pack: Int) = pack * SECTIONS_PER_PACK until (pack + 1) * SECTIONS_PER_PACK

    /**
     * Which of two versions of one chapter every device keeps: the newer generation ([PackChapter.version]),
     * else the one generated first (the other device's copy was a duplicate), else by content.
     * Positive when [a] wins, 0 when they are the same.
     */
    fun compare(a: PackChapter, b: PackChapter): Int {
        require(a.section == b.section)
        a.version.compareTo(b.version).let { if (it != 0) return it }
        b.updatedAt.compareTo(a.updatedAt).let { if (it != 0) return it }
        if (a == b) return 0
        return json.encodeToString(PackChapter.serializer(), a).compareTo(json.encodeToString(PackChapter.serializer(), b)).coerceIn(-1, 1)
    }

    /** Result of merging the local and remote content of one pack. */
    data class Merge(
        /** Remote chapters to store locally (they beat the local row or there is none). */
        val toImport: List<PackChapter>,
        /** The merged pack; differs from the remote one when the cloud needs an update. */
        val merged: List<PackChapter>,
    ) {
        fun uploadNeeded(remote: List<PackChapter>?) = merged != (remote ?: emptyList<PackChapter>()).sortedBy { it.section }
    }

    /** Per-section union keeping the winner; [remote] null when the file is missing or stale. */
    fun merge(local: List<PackChapter>, remote: List<PackChapter>?): Merge {
        val localBySection = local.associateBy { it.section }
        val remoteBySection = remote.orEmpty().associateBy { it.section }
        val toImport = mutableListOf<PackChapter>()
        val merged = mutableListOf<PackChapter>()
        for (section in (localBySection.keys + remoteBySection.keys).sorted()) {
            val l = localBySection[section]
            val r = remoteBySection[section]
            when {
                r == null -> merged += l!!
                l == null -> { merged += r; toImport += r }
                compare(l, r) >= 0 -> merged += l
                else -> { merged += r; toImport += r }
            }
        }
        return Merge(toImport, merged)
    }

    /** The memory every device keeps: the later one, else by content. Positive when [a] wins. */
    fun compare(a: PackMemory, b: PackMemory): Int {
        a.updatedAt.compareTo(b.updatedAt).let { if (it != 0) return it }
        if (a == b) return 0
        return json.encodeToString(PackMemory.serializer(), a).compareTo(json.encodeToString(PackMemory.serializer(), b)).coerceIn(-1, 1)
    }

    fun encode(file: PackFile): ByteArray = json.encodeToString(PackFile.serializer(), file).toByteArray()

    /** Null for unreadable files and other formats; a newer [PackFile.version] is read as far as it goes. */
    fun decode(bytes: ByteArray): PackFile? =
        runCatching { json.decodeFromString(PackFile.serializer(), bytes.toString(Charsets.UTF_8)) }.getOrNull()
            ?.takeIf { it.format == FORMAT }
}

@Serializable
data class PackFile(
    val format: String = CommentPacks.FORMAT,
    val version: Int = CommentPacks.VERSION,
    /** The book's `castVersion` when written. */
    val epoch: Int,
    val chapters: List<PackChapter> = emptyList(),
    val memory: PackMemory? = null,
)

/** A finished chapter (done, fallback or skipped) and its generated comments. */
@Serializable
data class PackChapter(
    val section: Int,
    val status: String,
    val title: String = "",
    val summary: String = "",
    val chars: Int = 0,
    val topMean: Double = 0.0,
    val version: Int = 0,
    val model: String? = null,
    val updatedAt: Long,
    val comments: List<PackComment> = emptyList(),
)

/** A generated comment without the reader's marks (those sync as log records). */
@Serializable
data class PackComment(
    val id: String,
    val paragraph: Int,
    val paragraphCfi: String,
    val start: Int,
    val end: Int,
    val sentence: String,
    val sentenceHash: Long,
    val authorId: Int,
    val nick: String,
    val level: Int,
    val avatarSeed: Int,
    val text: String,
    val type: String,
    /** Likes from the circle, without the reader's own. */
    val likes: Int,
    val filler: Boolean = false,
    val fraction: Float,
    val createdAt: Long,
)

@Serializable
data class PackMemory(
    val card: String,
    val farSummary: String,
    val farUntil: Int,
    val coarse: Boolean,
    val updatedAt: Long,
)

internal fun ChapterStateEntity.toPack(comments: List<CommentEntity>) = PackChapter(
    section = section,
    status = status,
    title = title,
    summary = summary,
    chars = chars,
    topMean = topMean,
    version = version,
    model = model,
    updatedAt = updatedAt,
    comments = comments.filter { it.version == version }.sortedBy { it.id }.map { it.toPack() },
)

internal fun CommentEntity.toPack() = PackComment(
    id = id,
    paragraph = paragraph,
    paragraphCfi = paragraphCfi,
    start = start,
    end = end,
    sentence = sentence,
    sentenceHash = sentenceHash,
    authorId = authorId,
    nick = nick,
    level = level,
    avatarSeed = avatarSeed,
    text = text,
    type = type,
    likes = if (liked) (likes - 1).coerceAtLeast(0) else likes,
    filler = filler,
    fraction = fraction,
    createdAt = createdAt,
)

internal fun PackChapter.toEntity(fileHash: String) = ChapterStateEntity(
    fileHash = fileHash,
    section = section,
    status = status,
    title = title,
    summary = summary,
    chars = chars,
    topMean = topMean,
    version = version,
    model = model,
    comments = comments.size,
    updatedAt = updatedAt,
    remote = true,
)

internal fun PackComment.toEntity(fileHash: String, section: Int, version: Int) = CommentEntity(
    id = id,
    fileHash = fileHash,
    section = section,
    paragraph = paragraph,
    paragraphCfi = paragraphCfi,
    start = start,
    end = end,
    sentence = sentence,
    sentenceHash = sentenceHash,
    authorId = authorId,
    nick = nick,
    level = level,
    avatarSeed = avatarSeed,
    text = text,
    type = type,
    likes = likes,
    filler = filler,
    fraction = fraction,
    version = version,
    createdAt = createdAt,
)

internal fun BookMemoryEntity.toPack() = PackMemory(card, farSummary, farUntil, coarse, updatedAt)

internal fun PackMemory.toEntity(fileHash: String) =
    BookMemoryEntity(fileHash, card, farSummary, farUntil, coarse, updatedAt, remote = true)
