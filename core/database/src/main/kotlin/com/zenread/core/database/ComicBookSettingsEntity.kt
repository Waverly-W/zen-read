package com.zenread.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey
import com.zenread.core.model.ComicBookSettings
import com.zenread.core.model.ComicDoublePage
import com.zenread.core.model.ComicReadingMode
import com.zenread.core.model.ComicScaleType
import com.zenread.core.model.ComicWidePage

/**
 * A comic's own reader settings (docs/comic-reader.md §7); a null column follows the global
 * `comic_settings`. Written only when the user changes a setting in the reader, never for
 * auto-detected values. Enum columns hold the enum's name. Deleted with the book. Not synced
 * yet; [updatedAt] is its future sync clock. Added in schema v7.
 */
@Entity(
    tableName = "comic_book_settings",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id"],
            childColumns = ["book_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class ComicBookSettingsEntity(
    @PrimaryKey @ColumnInfo(name = "book_id") val bookId: Long,
    /** [ComicReadingMode] name. */
    @ColumnInfo(name = "reading_mode") val readingMode: String? = null,
    /** [ComicScaleType] name. */
    @ColumnInfo(name = "scale_type") val scaleType: String? = null,
    /** [ComicDoublePage] name. */
    @ColumnInfo(name = "double_page") val doublePage: String? = null,
    @ColumnInfo(name = "crop_borders") val cropBorders: Boolean? = null,
    /** [ComicWidePage] name (wide-page handling: none / split / rotate). */
    @ColumnInfo(name = "split_wide") val splitWide: String? = null,
    @ColumnInfo(name = "spread_offset", defaultValue = "0") val spreadOffset: Int = 0,
    /** PDF opened in the comic reader ([ComicBookSettings.pdfAsComic]). Added in schema v9. */
    @ColumnInfo(name = "pdf_as_comic", defaultValue = "0") val pdfAsComic: Boolean = false,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/** Unknown enum names (e.g. written by a newer version) read as null, i.e. follow the global setting. */
fun ComicBookSettingsEntity.asModel() = ComicBookSettings(
    readingMode = readingMode.toEnumOrNull<ComicReadingMode>(),
    scaleType = scaleType.toEnumOrNull<ComicScaleType>(),
    doublePage = doublePage.toEnumOrNull<ComicDoublePage>(),
    spreadOffset = spreadOffset,
    cropBorders = cropBorders,
    widePage = splitWide.toEnumOrNull<ComicWidePage>(),
    pdfAsComic = pdfAsComic,
)

fun ComicBookSettings.toEntity(bookId: Long, updatedAt: Long) = ComicBookSettingsEntity(
    bookId = bookId,
    readingMode = readingMode?.name,
    scaleType = scaleType?.name,
    doublePage = doublePage?.name,
    cropBorders = cropBorders,
    splitWide = widePage?.name,
    spreadOffset = spreadOffset,
    pdfAsComic = pdfAsComic,
    updatedAt = updatedAt,
)

private inline fun <reified E : Enum<E>> String?.toEnumOrNull(): E? =
    this?.let { name -> enumValues<E>().firstOrNull { it.name == name } }
