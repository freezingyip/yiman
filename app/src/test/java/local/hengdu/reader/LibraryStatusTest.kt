package local.hengdu.reader

import eu.kanade.tachiyomi.data.library.shouldRefresh
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.source.local.LocalSource
import kotlin.time.Instant

class LibraryStatusTest {
    private val book = LibraryManga(
        manga = Manga.create().copy(id = 7, source = 123),
        categories = emptyList(),
        totalChapters = 100,
        readCount = 100,
        bookmarkCount = 0,
        latestUpload = null,
        chapterFetchedAt = null,
        lastRead = Instant.fromEpochMilliseconds(1000),
    )

    @Test
    fun `reading history keeps the shortcut available when rereading a finished book`() {
        book.canContinueReading shouldBe true
        book.copy(lastRead = null).canContinueReading shouldBe false
        book.copy(lastRead = null, readCount = 0).canContinueReading shouldBe true
        book.copy(totalChapters = 0, readCount = 0).canContinueReading shouldBe false
    }

    @Test
    fun `two new chapters count once and stale ids and read books do not count`() {
        val library = listOf(book.copy(readCount = 98), book.copy(manga = book.manga.copy(id = 8)))
        library.count { it.hasUnseenUpdate(setOf("7", "8", "9")) } shouldBe 1
        library.count { it.hasUnseenUpdate(setOf("8", "9")) } shouldBe 0
    }

    @Test
    fun `offline refresh and reconnection cover each source once`() {
        val local = book.copy(manga = book.manga.copy(source = LocalSource.ID))
        val library = listOf(local, book)
        library.filter { it.shouldRefresh(offline = true, remoteOnly = false) } shouldBe listOf(local)
        library.filter { it.shouldRefresh(offline = false, remoteOnly = true) } shouldBe listOf(book)
        library.filter { it.shouldRefresh(offline = false, remoteOnly = false) } shouldBe library
    }
}
