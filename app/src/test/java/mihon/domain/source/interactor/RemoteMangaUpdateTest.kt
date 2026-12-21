package mihon.domain.source.interactor

import eu.kanade.domain.manga.model.toSManga
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaRemoteUpdate
import kotlin.time.Instant

class RemoteMangaUpdateTest {
    private val manga = Manga.create().copy(
        id = 1,
        title = "Manga",
        author = "Author",
        artist = "Artist",
        description = "Description",
        genre = listOf("Action"),
        status = 1,
        thumbnailUrl = "https://example.invalid/cover.png",
        initialized = true,
        updateStrategy = UpdateStrategy.ONLY_FETCH_ONCE,
        memo = buildJsonObject { put("source", "value") },
    )

    private val unchanged = MangaRemoteUpdate(
        id = manga.id,
        title = manga.title,
        author = manga.author,
        artist = manga.artist,
        description = manga.description,
        genre = manga.genre,
        status = manga.status,
        thumbnailUrl = manga.thumbnailUrl,
        updateStrategy = manga.updateStrategy,
        memo = manga.memo,
        initialized = manga.initialized,
        coverLastModified = null,
    )

    @Test
    fun `unchanged or omitted optional metadata does not require a database write`() {
        unchanged.changes(manga) shouldBe false
        unchanged.copy(title = null, author = null, artist = null, genre = null).changes(manga) shouldBe false
        unchanged.copy(description = null, thumbnailUrl = null).changes(manga) shouldBe false
    }

    @Test
    fun `actual changes and explicit empty values still update the database`() {
        unchanged.copy(title = "Updated").changes(manga) shouldBe true
        unchanged.copy(description = "").changes(manga) shouldBe true
        unchanged.copy(genre = emptyList()).changes(manga) shouldBe true
        unchanged.copy(memo = buildJsonObject {}).changes(manga) shouldBe true
        unchanged.copy(status = 2).changes(manga) shouldBe true
        unchanged.copy(initialized = false).changes(manga) shouldBe true
        unchanged.copy(coverLastModified = Instant.fromEpochMilliseconds(42)).changes(manga) shouldBe true
    }

    @Test
    fun `a source receives the existing update strategy`() {
        manga.toSManga().update_strategy shouldBe UpdateStrategy.ONLY_FETCH_ONCE
    }
}
