package tachiyomi.domain.chapter.interactor

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import kotlin.time.Instant

class ShouldUpdateDbChapterTest {
    private val shouldUpdate = ShouldUpdateDbChapter()

    @Test
    fun `missing source metadata does not repeatedly update the chapter`() {
        val source = Chapter.create()
        val saved = source.copy(dateUpload = Instant.fromEpochMilliseconds(1000), scanlator = "Group")

        shouldUpdate.await(saved, source) shouldBe false
        shouldUpdate.await(saved, source.copy(name = "Corrected name")) shouldBe true
        shouldUpdate.await(saved, source.copy(dateUpload = Instant.fromEpochMilliseconds(2000))) shouldBe true
        shouldUpdate.await(saved, source.copy(scanlator = "New group")) shouldBe true
    }
}
