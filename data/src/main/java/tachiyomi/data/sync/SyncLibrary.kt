package tachiyomi.data.sync

import app.cash.sqldelight.Query
import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import tachiyomi.data.Database
import tachiyomi.domain.manga.model.Manga
import java.io.Closeable
import kotlin.time.Instant

@Inject
@SingleIn(AppScope::class)
class SyncLibrary(private val database: Database) {
    private val queries get() = database.reading_syncQueries

    fun observeChanges(onChange: () -> Unit): Closeable {
        // Together these queries observe manga, chapters, history, categories and membership, but not our journal.
        val sources = listOf(queries.getSyncChapters(), queries.getSyncCategoryMembers())
        val listener = object : Query.Listener {
            override fun queryResultsChanged() = onChange()
        }
        sources.forEach { it.addListener(listener) }
        return Closeable { sources.forEach { it.removeListener(listener) } }
    }

    suspend fun <T> transact(block: suspend SyncLibrary.() -> T): T = withContext(Dispatchers.IO) {
        database.transactionWithResult { block(this@SyncLibrary) }
    }

    suspend fun loadSyncState(): String? = queries.getSyncState().awaitAsOneOrNull()

    suspend fun saveSyncState(value: String) {
        queries.saveSyncState(value)
    }

    suspend fun read(): Map<String, String> = buildMap {
        for (manga in queries.getSyncManga().awaitAsList()) {
            val book = Book(manga.source_id, manga.remote_url)
            put(
                book.key(MANGA),
                Json.encodeToString(MangaDetails(manga.remote_title, portableCover(manga.remote_cover))),
            )
            manga.user_favorite_at?.let { put(book.key(FAVORITE), it.toEpochMilliseconds().toString()) }
        }
        for (chapter in queries.getSyncChapters().awaitAsList()) {
            val book = Book(chapter.source_id, chapter.manga_url)
            val url = chapter.chapter_url
            put(
                book.key(CHAPTER, url),
                Json.encodeToString(
                    ChapterDetails(
                        chapter.remote_name,
                        chapter.remote_chapter_number,
                        chapter.remote_scanlator,
                        chapter.remote_order,
                    ),
                ),
            )
            if (chapter.user_read) put(book.key(READ, url), TRUE)
            if (chapter.user_bookmark) put(book.key(BOOKMARK, url), TRUE)
            if (chapter.read_at != null || chapter.user_last_page_read != 0) {
                put(
                    book.key(PROGRESS, url),
                    Json.encodeToString(Progress(chapter.user_last_page_read, chapter.read_at?.toEpochMilliseconds())),
                )
            }
        }
        for (name in queries.getSyncCategoryNames().awaitAsList()) {
            put(encodeKey(CATEGORY, name), TRUE)
        }
        for (membership in queries.getSyncCategoryMembers().awaitAsList()) {
            put(Book(membership.source_id, membership.remote_url).key(MEMBERSHIP, membership.name), TRUE)
        }
    }

    suspend fun apply(changes: Map<String, String?>) {
        val mutations = changes.map { (key, value) -> Mutation(decodeKey(key), value) }
        val (categories, bookChanges) = mutations.partition { it.kind == CATEGORY }

        for (category in categories) {
            val name = category.key[1]
            if (category.value == null) {
                queries.deleteSyncCategory(name)
            } else if (queries.getSyncCategoryId(name).awaitAsOneOrNull() == null) {
                database.categoryQueries.insert(flags = 0, name = name)
            }
        }

        for ((book, records) in bookChanges.groupBy { Book(it.key[1].toLong(), it.key[2]) }) {
            val mangaId = queries.getSyncMangaId(book.source, book.url).awaitAsOneOrNull()
                ?: createManga(book, records)
                ?: continue

            for (record in records) {
                when (record.kind) {
                    FAVORITE -> queries.setSyncFavorite(
                        favoriteAt = record.value?.toLong()?.let(Instant::fromEpochMilliseconds),
                        mangaId = mangaId,
                    )
                    MEMBERSHIP -> {
                        val categoryId = queries.getSyncCategoryId(record.key[3]).awaitAsOneOrNull() ?: continue
                        if (record.value == null) {
                            queries.deleteSyncCategoryMember(mangaId, categoryId)
                        } else {
                            database.manga_categoryQueries.insert(mangaId, categoryId)
                        }
                    }
                }
            }

            val chapters = records.filter { it.kind in chapterKinds }.groupBy { it.key[3] }
            for ((url, chapterRecords) in chapters) {
                applyChapter(mangaId, url, chapterRecords)
            }
        }
    }

    suspend fun recordPosition(chapterId: Long, onComplete: Boolean, page: Int, readAt: Instant) {
        transact {
            database.chapterQueries.update(
                userRead = true.takeIf { onComplete },
                userBookmark = null,
                userLastPageRead = page,
                stateDateFetch = null,
                id = chapterId,
            )
            queries.setSyncHistory(readAt = readAt, chapterId = chapterId)
        }
    }

    suspend fun recordReadingDuration(chapterId: Long, readAt: Instant, duration: Long) = withContext(Dispatchers.IO) {
        queries.addSyncReadDuration(readAt = readAt, duration = duration, chapterId = chapterId)
    }

    private suspend fun createManga(book: Book, records: List<Mutation>): Long? {
        if (records.none { it.value != null }) return null
        val details = records.firstOrNull { it.kind == MANGA }?.value?.let {
            Json.decodeFromString<MangaDetails>(it)
        }
        return database.mangaQueries.insertReturningId(
            sourceId = book.source,
            remoteUrl = book.url,
            remoteTitle = details?.title ?: book.url,
            remoteAuthor = null,
            remoteArtist = null,
            remoteDescription = null,
            remoteGenre = null,
            remoteStatus = 0,
            remoteCover = portableCover(details?.cover),
            remoteUpdateStrategy = UpdateStrategy.ALWAYS_UPDATE,
            remoteMemo = emptyMemo,
            userFavoriteAt = null,
            userNotes = "",
            userReaderFlags = 0,
            userChapterFlags = Manga.CHAPTER_SORTING_NUMBER,
            stateChapterLastUpdate = null,
            stateChapterNextUpdate = null,
            stateChapterFetchInterval = 0,
            stateCoverLastModified = null,
            stateInitialized = false,
        ).awaitAsOne()
    }

    private suspend fun applyChapter(mangaId: Long, url: String, records: List<Mutation>) {
        val chapterId = queries.getSyncChapterId(mangaId, url).awaitAsOneOrNull()
            ?: createChapter(mangaId, url, records)
            ?: return
        val read = records.firstOrNull { it.kind == READ }?.let { it.value != null }
        val bookmark = records.firstOrNull { it.kind == BOOKMARK }?.let { it.value != null }
        val positionChange = records.firstOrNull { it.kind == PROGRESS }
        val position = positionChange?.value?.let { Json.decodeFromString<Progress>(it) }

        if (read != null || bookmark != null || positionChange != null) {
            database.chapterQueries.update(
                userRead = read,
                userBookmark = bookmark,
                userLastPageRead = positionChange?.let { position?.page?.coerceAtLeast(0) ?: 0 },
                stateDateFetch = null,
                id = chapterId,
            )
        }
        if (positionChange != null) {
            val readAt = position?.readAt?.let(Instant::fromEpochMilliseconds)
            if (readAt == null) {
                queries.clearSyncHistory(chapterId)
            } else {
                queries.setSyncHistory(readAt, chapterId)
            }
        }
    }

    private suspend fun createChapter(mangaId: Long, url: String, records: List<Mutation>): Long? {
        if (records.none { it.value != null }) return null
        val details = records.firstOrNull { it.kind == CHAPTER }?.value?.let {
            Json.decodeFromString<ChapterDetails>(it)
        }
        return database.chapterQueries.insertReturningId(
            mangaId = mangaId,
            remoteUrl = url,
            remoteName = details?.name ?: url,
            remoteScanlator = details?.scanlator,
            remoteChapterNumber = details?.number ?: -1.0,
            remoteDateUpload = null,
            remoteOrder = details?.order ?: 0,
            remoteMemo = emptyMemo,
            userRead = false,
            userBookmark = false,
            userLastPageRead = 0,
            stateDateFetch = Instant.fromEpochMilliseconds(0),
        ).awaitAsOneOrNull() ?: queries.getSyncChapterId(mangaId, url).awaitAsOneOrNull()
    }

    private data class Book(val source: Long, val url: String) {
        fun key(kind: String, detail: String? = null): String = if (detail == null) {
            encodeKey(kind, source.toString(), url)
        } else {
            encodeKey(kind, source.toString(), url, detail)
        }
    }

    private data class Mutation(val key: List<String>, val value: String?) {
        val kind: String get() = key[0]
    }

    @Serializable
    private data class MangaDetails(val title: String, val cover: String?)

    @Serializable
    private data class ChapterDetails(val name: String, val number: Double, val scanlator: String?, val order: Long)

    @Serializable
    private data class Progress(val page: Int, val readAt: Long?)

    companion object {
        private const val MANGA = "manga"
        private const val FAVORITE = "favorite"
        private const val CATEGORY = "category"
        private const val MEMBERSHIP = "membership"
        private const val CHAPTER = "chapter"
        private const val READ = "read"
        private const val BOOKMARK = "bookmark"
        private const val PROGRESS = "progress"
        private const val TRUE = "true"
        private val chapterKinds = setOf(CHAPTER, READ, BOOKMARK, PROGRESS)
        private val emptyMemo = JsonObject(emptyMap())

        fun operationTime(key: String, value: String?, previousValue: String? = null): Long? {
            if (value == null) return null
            return when (decodeKey(key).first()) {
                FAVORITE -> value.toLong()
                PROGRESS -> {
                    val prior = previousValue?.let { Json.decodeFromString<Progress>(it).readAt }
                    Json.decodeFromString<Progress>(value).readAt?.takeUnless { it == prior }
                }
                else -> null
            }?.takeIf { it > 0 }
        }

        private fun portableCover(url: String?) = url?.takeIf { it.startsWith("https://") || it.startsWith("http://") }

        private fun encodeKey(vararg segments: String): String = Json.encodeToString(segments.toList())

        private fun decodeKey(key: String): List<String> {
            val segments = Json.decodeFromString<List<String>>(key)
            val expectedSize = when (segments.firstOrNull()) {
                CATEGORY -> 2
                MANGA, FAVORITE -> 3
                MEMBERSHIP, CHAPTER, READ, BOOKMARK, PROGRESS -> 4
                else -> error("Unknown reading sync record")
            }
            require(segments.size == expectedSize) { "Invalid reading sync record key" }
            return segments
        }
    }
}
