package local.hengdu.reader

import eu.kanade.presentation.library.components.resolveLibraryColumns
import eu.kanade.tachiyomi.ui.library.LibraryViewModel.LibraryData
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class LibraryGridTest {
    @Test
    fun manualColumnsOverrideAutomaticLayout() {
        resolveLibraryColumns(0, null) shouldBe 0
        resolveLibraryColumns(0, 5) shouldBe 5
        resolveLibraryColumns(3, 5) shouldBe 3
        resolveLibraryColumns(6, null) shouldBe 6
        resolveLibraryColumns(-1, 5) shouldBe 5
    }

    @Test
    fun `five columns start at book twenty one even when search returns fewer books`() {
        val library = LibraryData(totalBooks = 21, favorites = emptyList())
        library.fixedGridColumns shouldBe 5
        library.copy(totalBooks = 20).fixedGridColumns shouldBe null
        library.copy(totalBooks = 100).fixedGridColumns shouldBe 5
    }
}
