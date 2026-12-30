package com.zenread.core.common

import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds

/**
 * A book got a new file with the same text: its chapters were redone (docs/txt-chapters.md). The
 * library id stays; the file hash and every CFI change.
 */
class BookMove(
    val bookId: Long,
    val oldHash: String,
    val newHash: String,
    /** A point CFI of the old file as one of the new file; null when it is not one. */
    val mapLocation: (String) -> String?,
)

/**
 * Told after a book moved, to bring along what a module keeps outside the main database. Bound
 * into a set with `@Binds @IntoSet`. Called again for the same move only if it was interrupted.
 */
interface BookMoveListener {
    suspend fun onBookMoved(move: BookMove)
}

/**
 * Something that keeps a book open by itself, like read-aloud: asked to let go of it before its
 * file is replaced. Bound into a set with `@Binds @IntoSet`.
 */
interface BookHolder {
    fun release(bookId: Long)
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class BookMovesModule {
    @Multibinds
    abstract fun listeners(): Set<BookMoveListener>

    @Multibinds
    abstract fun holders(): Set<BookHolder>
}
