package local.hengdu.reader

import eu.kanade.tachiyomi.ui.library.LibraryViewModel.LibraryData
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class LibraryGridTest {
    @Test
    fun `five columns start at book twenty one even when search returns fewer books`() {
        val library = LibraryData(totalBooks = 21, favorites = emptyList())
        library.fixedGridColumns shouldBe 5
        library.copy(totalBooks = 20).fixedGridColumns shouldBe null
        library.copy(totalBooks = 100).fixedGridColumns shouldBe 5
    }
}
